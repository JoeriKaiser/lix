package com.lix.app.phonetics

import com.lix.app.domain.model.NormalizedContour
import com.lix.app.domain.model.PitchFrame
import com.lix.app.domain.model.ToneComparisonResult
import com.lix.app.domain.model.ToneOutcome
import kotlin.math.abs
import kotlin.math.ln

/**
 * Pure Kotlin acoustic tone-contour normalizer and comparator.
 *
 * Normalizes raw Hz F0 tracks onto Chao's 1.0..5.0 tone scale via P5-P95 log-F0 percentiles
 * (with a minimum log-frequency span floor so flat Tone 1 syllables do not amplify micro-jitter),
 * then compares shape (mean-centered banded DTW) and register height separately.
 */
object PitchContourAnalyzer {

    const val VOICED_CONFIDENCE_THRESHOLD = 0.5f
    const val CONTOUR_POINTS = 32

    private const val MIN_SPEECH_HZ = 60f
    private const val MAX_SPEECH_HZ = 650f

    /** Rejects vocal-fry subharmonics and octave-doubling outliers > ~0.78 octaves from utterance median. */
    private const val OCTAVE_LOW_RATIO = 0.58f
    private const val OCTAVE_HIGH_RATIO = 1.72f

    /** Minimum ~0.35-octave log-span floor so flat Tone 1 speech stays flat instead of amplifying jitter. */
    private const val MIN_LOG_SPAN = 0.24
    private const val DTW_BAND = 10
    private const val SHAPE_MATCH_THRESHOLD = 0.65f
    private const val REGISTER_SHIFT_THRESHOLD = 0.90f

    // Two selected replay clips are not enough to estimate even an advisory speaker range.
    private const val MIN_CALIBRATION_CLIPS = 3

    data class Calibration(val usableClipCount: Int, val boundsHz: Pair<Float, Float>?)

    /** Call separately for each voice. Filter within each clip, never across recording boundaries. */
    fun calibrate(clips: Collection<List<PitchFrame>>): Calibration {
        val pooled = if (clips.size >= MIN_CALIBRATION_CLIPS) ArrayList<Float>() else null
        var usableCount = 0
        for (clip in clips) {
            val track = extractVoicedTrack(clip)
            if (track.abstentionReason != null) continue
            usableCount++
            pooled?.addAll(track.hz)
        }
        if (pooled == null || usableCount < MIN_CALIBRATION_CLIPS) return Calibration(usableCount, null)
        pooled.sort()
        val low = percentile(pooled, 0.05)
        val high = percentile(pooled, 0.95)
        return Calibration(usableCount, if (hasUsableSpan(low, high)) low to high else null)
    }

    private fun hasUsableSpan(low: Float, high: Float): Boolean =
        low in MIN_SPEECH_HZ..MAX_SPEECH_HZ &&
            high in low..MAX_SPEECH_HZ &&
            ln(high.toDouble() / low) >= MIN_LOG_SPAN

    fun normalize(
        frames: List<PitchFrame>,
        speakerMinHz: Float? = null,
        speakerMaxHz: Float? = null,
        targetPoints: Int = CONTOUR_POINTS,
    ): NormalizedContour {
        val track = extractVoicedTrack(frames)
        val cleanVoiced = track.hz
        if (track.abstentionReason != null || targetPoints < NormalizedContour.MIN_RELIABLE_POINTS) {
            return NormalizedContour(
                points = emptyList(),
                minHz = 0f,
                maxHz = 0f,
                voicedFrameCount = cleanVoiced.size,
                abstentionReason = track.abstentionReason ?: "short_grid",
            )
        }

        val uttP5 = percentile(track.sorted, 0.05)
        val uttP95 = percentile(track.sorted, 0.95)
        val logP5 = ln(uttP5.toDouble())
        val logP95 = ln(uttP95.toDouble())
        val rawSpan = logP95 - logP5
        val shapeSpan = rawSpan.coerceAtLeast(MIN_LOG_SPAN)
        val shapeMin = (logP5 + logP95 - shapeSpan) / 2.0
        val shape = projectToGrid(cleanVoiced, targetPoints, shapeMin, shapeSpan)

        if (speakerMinHz != null && speakerMaxHz != null && hasUsableSpan(speakerMinHz, speakerMaxHz)) {
            // Don't expand a speaker's range to fit the very recording whose height we compare.
            val low = ln(speakerMinHz.toDouble())
            val high = ln(speakerMaxHz.toDouble())
            val overlay = if (speakerMinHz == uttP5 && speakerMaxHz == uttP95) {
                shape
            } else {
                projectToGrid(cleanVoiced, targetPoints, low, high - low)
            }
            return NormalizedContour(
                points = overlay,
                minHz = speakerMinHz,
                maxHz = speakerMaxHz,
                voicedFrameCount = cleanVoiced.size,
                hasSpeakerBounds = true,
                utterancePoints = if (overlay === shape) null else shape,
            )
        }

        return NormalizedContour(
            points = shape,
            minHz = uttP5,
            maxHz = uttP95,
            voicedFrameCount = cleanVoiced.size,
            usedSpanFloor = rawSpan < MIN_LOG_SPAN,
        )
    }

    fun compare(
        userContour: NormalizedContour,
        nativeContour: NormalizedContour,
    ): ToneComparisonResult? {
        if (!userContour.isReliable || !nativeContour.isReliable) return null

        // Speaker ranges can have very different widths. Neither range sets the shape scale.
        val userPts = userContour.utterancePoints ?: userContour.points
        val nativePts = nativeContour.utterancePoints ?: nativeContour.points
        val shapeError = bandedDtwDistance(
            userPts,
            userPts.average().toFloat(),
            nativePts,
            nativePts.average().toFloat(),
        )

        // A self-normalized curve has no speaker-relative height, even when its mean is close.
        val registerComparable = userContour.hasSpeakerBounds &&
            nativeContour.hasSpeakerBounds &&
            !userContour.usedSpanFloor &&
            !nativeContour.usedSpanFloor
        val registerShift = if (registerComparable) {
            (userContour.points.average() - nativeContour.points.average()).toFloat()
        } else {
            null
        }
        val outcome = classify(shapeError, registerShift)

        return ToneComparisonResult(
            userContour = userContour,
            nativeContour = nativeContour,
            shapeError = shapeError,
            registerShift = registerShift,
            diagnosis = buildDiagnosis(userPts, nativePts, outcome, registerShift),
            outcome = outcome,
        )
    }

    internal fun classify(shapeError: Float, registerShift: Float?): ToneOutcome = when {
        shapeError > SHAPE_MATCH_THRESHOLD -> ToneOutcome.SHAPE_MISMATCH
        registerShift == null -> ToneOutcome.SHAPE_ONLY
        abs(registerShift) > REGISTER_SHIFT_THRESHOLD -> ToneOutcome.HEIGHT_DIFFERENCE
        else -> ToneOutcome.AGREEMENT
    }

    private fun buildDiagnosis(
        userPts: List<Float>,
        nativePts: List<Float>,
        outcome: ToneOutcome,
        registerShift: Float?,
    ): String = when (outcome) {
        ToneOutcome.SHAPE_ONLY -> "Your pitch shape is close. Pitch height is uncertain."
        ToneOutcome.AGREEMENT -> "Pitch shape and relative height are close to the reference."
        ToneOutcome.HEIGHT_DIFFERENCE -> if (checkNotNull(registerShift) < 0f) {
            "Try the phrase a little higher in your range."
        } else {
            "Try the phrase a little lower in your range."
        }
        ToneOutcome.SHAPE_MISMATCH -> {
            val nativeDelta = nativePts.last() - nativePts.first()
            val userDelta = userPts.last() - userPts.first()
            when {
                nativeDelta <= -1.2f && userDelta > -0.5f ->
                    "The reference falls. Try lowering your pitch toward the end."
                nativeDelta >= 1.0f && userDelta < 0.3f ->
                    "The reference rises. Try lifting your pitch toward the end."
                nativePts.max() - nativePts.min() < 0.5f ->
                    "The reference stays level. Try keeping your pitch steady."
                else -> "Listen for where the reference pitch changes direction."
            }
        }
    }

    private class VoicedTrack(
        val hz: List<Float>,
        val sorted: List<Float>,
        val abstentionReason: String?,
    )

    private fun extractVoicedTrack(frames: List<PitchFrame>): VoicedTrack {
        val hz = ArrayList<Float>()
        var firstVoiced = -1
        var lastVoiced = -1
        var jumps = 0
        for ((index, frame) in frames.withIndex()) {
            if (frame.confidence !in VOICED_CONFIDENCE_THRESHOLD..1f || frame.pitchHz !in MIN_SPEECH_HZ..MAX_SPEECH_HZ) continue
            if (firstVoiced < 0) {
                firstVoiced = index
            } else {
                // Check the sequence we will actually resample, including across confidence gaps.
                val previous = hz.last()
                if (maxOf(previous, frame.pitchHz) > 1.2f * minOf(previous, frame.pitchHz)) jumps++
            }
            lastVoiced = index
            hz.add(frame.pitchHz)
        }
        val rawCount = hz.size
        if (rawCount < NormalizedContour.MIN_VOICED_FRAMES) return VoicedTrack(hz, emptyList(), "too_few_voiced")

        // Preserve the original left neighbor while removing isolated glitches in place.
        var left = hz.first()
        for (i in 1 until hz.lastIndex) {
            val current = hz[i]
            hz[i] = medianOf3(left, current, hz[i + 1])
            left = current
        }
        val sorted = hz.toMutableList()
        sorted.sort()
        val medianHz = sorted[sorted.size / 2]
        val minBand = medianHz * OCTAVE_LOW_RATIO
        val maxBand = medianHz * OCTAVE_HIGH_RATIO
        if (sorted.first() < minBand || sorted.last() > maxBand) {
            hz.removeAll { it !in minBand..maxBand }
            sorted.removeAll { it !in minBand..maxBand }
        }

        // Ignore quiet padding around an isolated phrase. Do not stretch sparse surviving frames
        // or a minority of stable pitch estimates into an apparently complete 32-point curve.
        val reason = when {
            hz.size < NormalizedContour.MIN_VOICED_FRAMES -> "too_few_voiced"
            hz.size * 4 < rawCount * 3 -> "octave_noise"
            hz.size * 3 < lastVoiced - firstVoiced + 1 -> "sparse_voicing"
            jumps * 4 > rawCount - 1 -> "unstable_pitch"
            else -> null
        }
        return VoicedTrack(hz, sorted, reason)
    }

    private fun medianOf3(a: Float, b: Float, c: Float): Float =
        maxOf(minOf(a, b), minOf(maxOf(a, b), c))

    private fun percentile(sorted: List<Float>, p: Double): Float {
        if (sorted.isEmpty()) return 0f
        val idx = ((sorted.size - 1) * p).coerceIn(0.0, (sorted.size - 1).toDouble())
        val lo = idx.toInt()
        val hi = (lo + 1).coerceAtMost(sorted.lastIndex)
        val frac = (idx - lo).toFloat()
        return sorted[lo] * (1f - frac) + sorted[hi] * frac
    }

    private fun projectToGrid(hz: List<Float>, count: Int, logMin: Double, logSpan: Double): List<Float> {
        fun project(index: Int): Float =
            (1.0 + 4.0 * (ln(hz[index].toDouble()) - logMin) / logSpan).toFloat().coerceIn(1f, 5f)

        val last = hz.lastIndex
        return List(count) { i ->
            val pos = i.toDouble() * last / (count - 1)
            val lo = pos.toInt()
            val frac = (pos - lo).toFloat()
            val left = project(lo)
            if (frac == 0f) left else left + (project(lo + 1) - left) * frac
        }
    }

    private fun bandedDtwDistance(a: List<Float>, meanA: Float, b: List<Float>, meanB: Float): Float {
        val n = a.size
        val m = b.size
        val band = maxOf(DTW_BAND, abs(n - m))
        var previous = FloatArray(m + 1) { Float.POSITIVE_INFINITY }
        var current = FloatArray(m + 1)
        previous[0] = 0f
        for (i in 1..n) {
            val start = maxOf(1, i - band)
            val end = minOf(m, i + band)
            current[start - 1] = Float.POSITIVE_INFINITY
            if (end < m) current[end + 1] = Float.POSITIVE_INFINITY
            val centeredA = a[i - 1] - meanA
            for (j in start..end) {
                val cost = abs(centeredA - (b[j - 1] - meanB))
                current[j] = cost + minOf(previous[j], current[j - 1], previous[j - 1])
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[m] / maxOf(n, m).toFloat()
    }
}
