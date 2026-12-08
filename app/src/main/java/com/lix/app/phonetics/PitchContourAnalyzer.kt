package com.lix.app.phonetics

import com.lix.app.domain.model.NormalizedContour
import com.lix.app.domain.model.PitchFrame
import com.lix.app.domain.model.ToneComparisonResult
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

    /**
     * Computes speaker-wide P5 and P95 voiced Hz bounds across multiple clips when available,
     * preserving true register height on short single-syllable utterances.
     */
    fun estimateSpeakerBoundsHz(allFrames: List<PitchFrame>): Pair<Float, Float>? {
        val voiced = extractCleanVoicedHz(allFrames)
        if (voiced.size < 12) return null
        val sorted = voiced.sorted()
        val p5 = percentile(sorted, 0.05)
        val p95 = percentile(sorted, 0.95)
        return if (p95 > p5 * 1.15f) p5 to p95 else null
    }

    fun normalize(
        frames: List<PitchFrame>,
        speakerMinHz: Float? = null,
        speakerMaxHz: Float? = null,
        targetPoints: Int = CONTOUR_POINTS,
    ): NormalizedContour {
        val cleanVoiced = extractCleanVoicedHz(frames)
        if (cleanVoiced.size < NormalizedContour.MIN_VOICED_FRAMES) {
            return NormalizedContour(
                points = emptyList(),
                minHz = 0f,
                maxHz = 0f,
                voicedFrameCount = cleanVoiced.size,
            )
        }

        val sorted = cleanVoiced.sorted()
        val uttP5 = percentile(sorted, 0.05)
        val uttP95 = percentile(sorted, 0.95)
        val hasSpeakerBounds = speakerMinHz != null && speakerMaxHz != null && speakerMaxHz > speakerMinHz * 1.15f

        val refMinHz = if (hasSpeakerBounds) minOf(speakerMinHz, uttP5) else uttP5
        val refMaxHz = if (hasSpeakerBounds) maxOf(speakerMaxHz, uttP95) else uttP95

        var logMin = ln(refMinHz.toDouble())
        var logMax = ln(refMaxHz.toDouble())
        val rawSpan = logMax - logMin
        val usedSpanFloor = rawSpan < MIN_LOG_SPAN
        if (usedSpanFloor) {
            val mid = (logMin + logMax) / 2.0
            logMin = mid - (MIN_LOG_SPAN / 2.0)
            logMax = mid + (MIN_LOG_SPAN / 2.0)
        }
        val safeSpan = (logMax - logMin).coerceAtLeast(MIN_LOG_SPAN)

        val chaoSeries = cleanVoiced.map { hz ->
            val t = 1.0 + 4.0 * ((ln(hz.toDouble()) - logMin) / safeSpan)
            t.toFloat().coerceIn(1.0f, 5.0f)
        }

        val resampled = resampleToGrid(chaoSeries, targetPoints)
        return NormalizedContour(
            points = resampled,
            minHz = refMinHz,
            maxHz = refMaxHz,
            voicedFrameCount = cleanVoiced.size,
            usedSpanFloor = usedSpanFloor && !hasSpeakerBounds,
            hasSpeakerBounds = hasSpeakerBounds,
        )
    }

    fun compare(
        userContour: NormalizedContour,
        nativeContour: NormalizedContour,
    ): ToneComparisonResult? {
        if (!userContour.isReliable || !nativeContour.isReliable) return null

        val userPts = userContour.points
        val nativePts = nativeContour.points
        val userMean = userPts.average().toFloat()
        val nativeMean = nativePts.average().toFloat()

        // Register height is only apples-to-apples when BOTH contours share multi-clip speaker
        // calibration and neither hit the flat-tone span floor. Comparing a speaker-calibrated
        // learner against a single-clip self-normalized native creates ~1.0 Chao phantom bias.
        val registerComparable = userContour.hasSpeakerBounds &&
            nativeContour.hasSpeakerBounds &&
            !userContour.usedSpanFloor &&
            !nativeContour.usedSpanFloor
        val registerShift = if (registerComparable) userMean - nativeMean else 0f

        val userCentered = userPts.map { it - userMean }
        val nativeCentered = nativePts.map { it - nativeMean }
        val shapeError = bandedDtwDistance(userCentered, nativeCentered, DTW_BAND)

        val isGood = shapeError <= SHAPE_MATCH_THRESHOLD &&
            (!registerComparable || abs(registerShift) <= REGISTER_SHIFT_THRESHOLD)
        val diagnosis = buildDiagnosis(
            userPts = userPts,
            nativePts = nativePts,
            shapeError = shapeError,
            registerShift = registerShift,
            isGood = isGood,
        )

        return ToneComparisonResult(
            userContour = userContour,
            nativeContour = nativeContour,
            shapeError = shapeError,
            registerShift = registerShift,
            diagnosis = diagnosis,
            isGoodMatch = isGood,
        )
    }

    private fun buildDiagnosis(
        userPts: List<Float>,
        nativePts: List<Float>,
        shapeError: Float,
        registerShift: Float,
        isGood: Boolean,
    ): String {
        if (isGood) return "Strong tone contour match."
        if (shapeError > SHAPE_MATCH_THRESHOLD) {
            val nativeDelta = nativePts.last() - nativePts.first()
            val userDelta = userPts.last() - userPts.first()
            return when {
                nativeDelta <= -1.2f && userDelta > -0.5f ->
                    "Native drops sharply here; let your pitch fall cleanly."
                nativeDelta >= 1.0f && userDelta < 0.3f ->
                    "Native rises here; lift your pitch smoothly toward the end."
                nativePts.min() <= 1.8f && userPts.min() >= 2.4f ->
                    "Try dipping lower into your vocal range on the third tone."
                else ->
                    "Pitch curve drifted from the native contour; listen and match the shape."
            }
        }
        return if (registerShift < 0f) {
            "Contour shape is close; try starting slightly higher in your range."
        } else {
            "Contour shape is close; try starting slightly lower in your range."
        }
    }

    private fun extractCleanVoicedHz(frames: List<PitchFrame>): List<Float> {
        val raw = frames
            .filter { it.confidence >= VOICED_CONFIDENCE_THRESHOLD && it.pitchHz in MIN_SPEECH_HZ..MAX_SPEECH_HZ }
            .map { it.pitchHz }
        if (raw.size < 3) return raw

        // 3-point median filter strips isolated 1-frame octave glitches while preserving tone slopes.
        val smoothed = ArrayList<Float>(raw.size)
        for (i in raw.indices) {
            if (i == 0 || i == raw.lastIndex) {
                smoothed.add(raw[i])
            } else {
                smoothed.add(medianOf3(raw[i - 1], raw[i], raw[i + 1]))
            }
        }
        if (smoothed.size < NormalizedContour.MIN_VOICED_FRAMES) return smoothed

        // Reject creaky-voice / octave-halving clusters far from the utterance median F0.
        val sorted = smoothed.sorted()
        val medianHz = sorted[sorted.size / 2]
        val minBand = medianHz * OCTAVE_LOW_RATIO
        val maxBand = medianHz * OCTAVE_HIGH_RATIO
        val inBand = smoothed.filter { it in minBand..maxBand }
        return if (inBand.size >= NormalizedContour.MIN_VOICED_FRAMES) inBand else smoothed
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

    private fun resampleToGrid(series: List<Float>, count: Int): List<Float> {
        if (series.isEmpty() || count <= 0) return emptyList()
        if (series.size == 1) return List(count) { series[0] }
        val out = ArrayList<Float>(count)
        val lastIdx = series.lastIndex.toDouble()
        for (i in 0 until count) {
            val pos = if (count == 1) 0.0 else (i.toDouble() / (count - 1).toDouble()) * lastIdx
            val lo = pos.toInt().coerceIn(0, series.lastIndex)
            val hi = (lo + 1).coerceAtMost(series.lastIndex)
            val frac = (pos - lo).toFloat()
            out.add(series[lo] * (1f - frac) + series[hi] * frac)
        }
        return out
    }

    private fun bandedDtwDistance(a: List<Float>, b: List<Float>, band: Int): Float {
        val n = a.size
        val m = b.size
        if (n == 0 || m == 0) return Float.POSITIVE_INFINITY
        val effectiveBand = maxOf(band, abs(n - m))
        val inf = 1e9f
        val dp = Array(n + 1) { FloatArray(m + 1) { inf } }
        dp[0][0] = 0f
        for (i in 1..n) {
            val jStart = maxOf(1, i - effectiveBand)
            val jEnd = minOf(m, i + effectiveBand)
            for (j in jStart..jEnd) {
                val cost = abs(a[i - 1] - b[j - 1])
                dp[i][j] = cost + minOf(dp[i - 1][j], dp[i][j - 1], dp[i - 1][j - 1])
            }
        }
        return dp[n][m] / maxOf(n, m).toFloat()
    }
}
