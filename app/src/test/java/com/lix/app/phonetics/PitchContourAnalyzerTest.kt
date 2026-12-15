package com.lix.app.phonetics

import com.lix.app.domain.model.PitchFrame
import com.lix.app.domain.model.ToneOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PitchContourAnalyzerTest {

    @Test
    fun `male and female speakers producing the same falling Tone 4 contour match cleanly`() {
        val maleFrames = linearSweepFrames(startHz = 165f, endHz = 100f, count = 20)
        val femaleFrames = linearSweepFrames(startHz = 310f, endHz = 190f, count = 20)

        val maleContour = PitchContourAnalyzer.normalize(maleFrames)
        val femaleContour = PitchContourAnalyzer.normalize(femaleFrames)
        val comparison = requireNotNull(PitchContourAnalyzer.compare(maleContour, femaleContour))

        assertTrue("Expected cross-register Tone 4 match, got: ${comparison.diagnosis}", comparison.isGoodMatch)
        assertTrue("Expected low shape error, got ${comparison.shapeError}", comparison.shapeError < 0.25f)
    }

    @Test
    fun `flat high Tone 1 learner with speaker bounds matches standalone flat Tone 1 native clip without false register error`() {
        // Learner nails high Tone 1 at 170 Hz within their 105..175 Hz session range (Chao ~4.8).
        val userTone1 = linearSweepFrames(startHz = 170f, endHz = 169f, count = 20)
        // Standalone native Tone 1 clip (260 Hz flat) triggers MIN_LOG_SPAN -> centered at Chao 3.0.
        val nativeTone1 = linearSweepFrames(startHz = 260f, endHz = 259f, count = 20)

        val userContour = PitchContourAnalyzer.normalize(userTone1, speakerMinHz = 105f, speakerMaxHz = 175f)
        val nativeContour = PitchContourAnalyzer.normalize(nativeTone1)

        assertTrue("Expected standalone flat native clip to flag usedSpanFloor", nativeContour.usedSpanFloor)
        val comparison = requireNotNull(PitchContourAnalyzer.compare(userContour, nativeContour))
        assertTrue("Matching level contours must not fail the shape check: ${comparison.diagnosis}", comparison.isGoodMatch)
        assertNull(comparison.registerShift)
        assertEquals(ToneOutcome.SHAPE_ONLY, comparison.outcome)
    }

    @Test
    fun `deliberate flat Tone 1 against falling Tone 4 flags a contour mismatch with actionable diagnosis`() {
        val flatTone1 = linearSweepFrames(startHz = 165f, endHz = 164f, count = 20)
        val fallingTone4 = linearSweepFrames(startHz = 290f, endHz = 175f, count = 20)

        val userContour = PitchContourAnalyzer.normalize(flatTone1, speakerMinHz = 105f, speakerMaxHz = 175f)
        val nativeContour = PitchContourAnalyzer.normalize(fallingTone4)
        val comparison = requireNotNull(PitchContourAnalyzer.compare(userContour, nativeContour))

        assertFalse("Flat Tone 1 should not pass as falling Tone 4", comparison.isGoodMatch)
        assertEquals(ToneOutcome.SHAPE_MISMATCH, comparison.outcome)
        val reverse = requireNotNull(PitchContourAnalyzer.compare(nativeContour, userContour))
        assertEquals(ToneOutcome.SHAPE_MISMATCH, reverse.outcome)
        assertTrue(reverse.diagnosis.contains("level"))
        assertTrue(
            "Expected falling-pitch guidance, got: ${comparison.diagnosis}",
            comparison.diagnosis.contains("drops", ignoreCase = true) ||
                comparison.diagnosis.contains("fall", ignoreCase = true),
        )
    }

    @Test
    fun `flat utterance against rising Tone 2 recommends lifting pitch`() {
        val flatUser = linearSweepFrames(startHz = 135f, endHz = 136f, count = 20)
        val risingTone2 = linearSweepFrames(startHz = 180f, endHz = 290f, count = 20)

        val comparison = requireNotNull(
            PitchContourAnalyzer.compare(
                PitchContourAnalyzer.normalize(flatUser, speakerMinHz = 105f, speakerMaxHz = 175f),
                PitchContourAnalyzer.normalize(risingTone2),
            ),
        )
        assertFalse(comparison.isGoodMatch)
        assertTrue("Expected rising cue, got: ${comparison.diagnosis}", comparison.diagnosis.contains("rises", ignoreCase = true))
    }

    @Test
    fun `median filter removes isolated single-frame octave glitch`() {
        val frames = linearSweepFrames(150f, 150f, 12).toMutableList()
        frames[6] = PitchFrame(timeMs = 96, pitchHz = 480f, confidence = 0.95f)

        val contour = PitchContourAnalyzer.normalize(frames)
        assertTrue(contour.isReliable)
        assertTrue("Single-frame spike should be smoothed away", contour.points.max() - contour.points.min() < 0.25f)
    }

    @Test
    fun `rejects multi-frame vocal-fry octave-halving cluster so Chao range is not compressed`() {
        // Reproduces Session 19 Zephyr native clip: ~20 frames at 220-305 Hz plus 3 creaky frames at 81 Hz.
        val frames = linearSweepFrames(305f, 220f, 20).toMutableList()
        frames.add(PitchFrame(timeMs = 320, pitchHz = 81f, confidence = 0.8f))
        frames.add(PitchFrame(timeMs = 336, pitchHz = 82f, confidence = 0.8f))
        frames.add(PitchFrame(timeMs = 352, pitchHz = 81f, confidence = 0.8f))

        val contour = PitchContourAnalyzer.normalize(frames)
        assertTrue(contour.isReliable)
        assertTrue("Creaky 81 Hz outliers must be stripped; minHz was ${contour.minHz}", contour.minHz >= 180f)
    }

    @Test
    fun `mismatched contour lengths wider than DTW band still produce finite comparison`() {
        val shortContour = PitchContourAnalyzer.normalize(linearSweepFrames(240f, 150f, 20), targetPoints = 10)
        val longContour = PitchContourAnalyzer.normalize(linearSweepFrames(240f, 150f, 20), targetPoints = 32)

        val comparison = requireNotNull(PitchContourAnalyzer.compare(shortContour, longContour))
        assertTrue("Expected finite DTW error, got ${comparison.shapeError}", comparison.shapeError < 1.0f)
        assertTrue(comparison.isGoodMatch)
    }

    @Test
    fun `low-confidence silence frames are discarded and return null comparison safely`() {
        val silentFrames = List(16) { idx -> PitchFrame(timeMs = idx * 16, pitchHz = 200f, confidence = 0.1f) }
        val voicedFrames = linearSweepFrames(startHz = 200f, endHz = 280f, count = 16)

        val silentContour = PitchContourAnalyzer.normalize(silentFrames)
        val voicedContour = PitchContourAnalyzer.normalize(voicedFrames)

        assertFalse(silentContour.isReliable)
        assertEquals(0, silentContour.voicedFrameCount)
        assertNull(PitchContourAnalyzer.compare(silentContour, voicedContour))
    }

    @Test
    fun `Session 21 regression - falling Tone 4 pair with trailing neutral tone passes against single-clip native without phantom register shift`() {
        // Reproduces Session 21 tai_gui_le: learner voices tai (185->115) + gui (180->112) + low neutral le (108),
        // while single-clip native only voices tai + gui (115->84, 120->88) without multi-clip speaker bounds.
        val userFrames = linearSweepFrames(185f, 115f, 12) +
            linearSweepFrames(180f, 112f, 12) +
            linearSweepFrames(110f, 106f, 8)
        val nativeFrames = linearSweepFrames(115f, 84f, 8) +
            linearSweepFrames(120f, 88f, 8)

        // Symmetric utterance normalization (as ReplayFixCoordinator uses when nativeBounds == null).
        val userContour = PitchContourAnalyzer.normalize(userFrames)
        val nativeContour = PitchContourAnalyzer.normalize(nativeFrames)
        val comparison = requireNotNull(PitchContourAnalyzer.compare(userContour, nativeContour))

        assertNull(comparison.registerShift)
        assertEquals(ToneOutcome.SHAPE_ONLY, comparison.outcome)
        assertTrue("Expected the falling shapes to match despite the neutral ending: $comparison", comparison.isGoodMatch)

        // Flat wrong-tone utterance must still fail shape check cleanly.
        val flatWrong = PitchContourAnalyzer.normalize(linearSweepFrames(150f, 152f, 24))
        val wrongComp = requireNotNull(PitchContourAnalyzer.compare(flatWrong, nativeContour))
        assertFalse("Flat tone must still fail against falling tai_gui_le", wrongComp.isGoodMatch)
    }

    @Test
    fun `asymmetric calibration disables phantom register shift when only one contour has speaker bounds`() {
        val userFrames = linearSweepFrames(175f, 112f, 20)
        val nativeFrames = linearSweepFrames(115f, 87f, 16)

        val userSpeakerCalibrated = PitchContourAnalyzer.normalize(userFrames, speakerMinHz = 107f, speakerMaxHz = 229f)
        val nativeSingleClip = PitchContourAnalyzer.normalize(nativeFrames)
        val comparison = requireNotNull(PitchContourAnalyzer.compare(userSpeakerCalibrated, nativeSingleClip))

        assertNull(comparison.registerShift)
        assertEquals(ToneOutcome.SHAPE_ONLY, comparison.outcome)
    }

    @Test
    fun `Session 29 recorded distances distinguish close shape from advisory height`() {
        // Recorded decision inputs, not reconstructed audio or independent pronunciation labels.
        // 为什么: the old combined check rejected both retries. With height supplied,
        // both are shape matches with advice; the two selected clips per side leave height unknown.
        assertEquals(ToneOutcome.SHAPE_MISMATCH, PitchContourAnalyzer.classify(1.03f, 1.03f))
        assertEquals(ToneOutcome.SHAPE_MISMATCH, PitchContourAnalyzer.classify(1.03f, null))
        for ((shape, shift) in listOf(0.55f to 1.03f, 0.64f to 1.39f)) {
            assertEquals(ToneOutcome.HEIGHT_DIFFERENCE, PitchContourAnalyzer.classify(shape, shift))
            assertEquals(ToneOutcome.SHAPE_ONLY, PitchContourAnalyzer.classify(shape, null))
        }

        // 你还好吗: the original was a shape mismatch and the retry was a shape match.
        assertEquals(ToneOutcome.SHAPE_MISMATCH, PitchContourAnalyzer.classify(0.77f, 0.18f))
        assertEquals(ToneOutcome.SHAPE_MISMATCH, PitchContourAnalyzer.classify(0.77f, null))
        assertEquals(ToneOutcome.AGREEMENT, PitchContourAnalyzer.classify(0.39f, -0.34f))
        assertEquals(ToneOutcome.SHAPE_ONLY, PitchContourAnalyzer.classify(0.39f, null))
    }

    @Test
    fun `shape threshold and absolute register threshold remain inclusive`() {
        assertEquals(ToneOutcome.AGREEMENT, PitchContourAnalyzer.classify(0.65f, -0.90f))
        assertEquals(ToneOutcome.AGREEMENT, PitchContourAnalyzer.classify(0.65f, 0.90f))
        assertEquals(ToneOutcome.HEIGHT_DIFFERENCE, PitchContourAnalyzer.classify(0.65f, -0.901f))
        assertEquals(ToneOutcome.HEIGHT_DIFFERENCE, PitchContourAnalyzer.classify(0.65f, 0.901f))
        assertEquals(ToneOutcome.SHAPE_MISMATCH, PitchContourAnalyzer.classify(0.651f, 0f))
    }

    @Test
    fun `same rising shape in different parts of each speakers range gets a directional cue not rejection`() {
        val lower = PitchContourAnalyzer.normalize(linearSweepFrames(110f, 130f, 24), 100f, 200f)
        val higher = PitchContourAnalyzer.normalize(linearSweepFrames(264f, 312f, 24), 160f, 320f)
        val up = requireNotNull(PitchContourAnalyzer.compare(lower, higher))
        val down = requireNotNull(PitchContourAnalyzer.compare(higher, lower))
        assertEquals(ToneOutcome.HEIGHT_DIFFERENCE, up.outcome)
        assertEquals(ToneOutcome.HEIGHT_DIFFERENCE, down.outcome)
        assertTrue(up.isGoodMatch && down.isGoodMatch)
        assertTrue(up.diagnosis.contains("higher"))
        assertTrue(down.diagnosis.contains("lower"))
        assertEquals(0f, up.shapeError, 0.001f)
        assertEquals(-requireNotNull(up.registerShift), requireNotNull(down.registerShift), 0.001f)

        val identical = requireNotNull(PitchContourAnalyzer.compare(lower, lower))
        assertEquals(ToneOutcome.AGREEMENT, identical.outcome)
        assertEquals(0f, requireNotNull(identical.registerShift), 0.001f)
    }

    @Test
    fun `calibration widths do not change the shape decision`() {
        val learnerFrames = linearSweepFrames(200f, 140f, 24)
        val referenceFrames = learnerFrames.map { it.copy(pitchHz = it.pitchHz * 1.5f) }
        val learner = PitchContourAnalyzer.normalize(learnerFrames, 140f, 200f)
        val reference = PitchContourAnalyzer.normalize(referenceFrames, 80f, 500f)
        val flat = PitchContourAnalyzer.normalize(linearSweepFrames(200f, 200f, 24), 140f, 200f)

        val calibrated = requireNotNull(PitchContourAnalyzer.compare(learner, reference))
        val oneRange = requireNotNull(PitchContourAnalyzer.compare(learner, PitchContourAnalyzer.normalize(referenceFrames)))
        assertTrue(calibrated.isGoodMatch)
        assertTrue(oneRange.isGoodMatch)
        assertEquals(0f, calibrated.shapeError, 0.001f)
        assertEquals(calibrated.shapeError, oneRange.shapeError, 0.001f)
        assertNull(oneRange.registerShift)
        assertEquals(ToneOutcome.SHAPE_MISMATCH, requireNotNull(PitchContourAnalyzer.compare(flat, reference)).outcome)
    }

    @Test
    fun `a recording above its calibrated range keeps its shape and does not widen the range`() {
        val referenceFrames = linearSweepFrames(130f, 165f, 24)
        val learnerFrames = referenceFrames.map { it.copy(pitchHz = it.pitchHz * 2f) }
        val learner = PitchContourAnalyzer.normalize(learnerFrames, 100f, 200f)
        val reference = PitchContourAnalyzer.normalize(referenceFrames, 100f, 200f)

        val comparison = requireNotNull(PitchContourAnalyzer.compare(learner, reference))
        assertEquals(200f, learner.maxHz, 0f)
        assertEquals(0f, comparison.shapeError, 0.001f)
        assertEquals(ToneOutcome.HEIGHT_DIFFERENCE, comparison.outcome)
        assertTrue(requireNotNull(comparison.registerShift) > 0.90f)
        assertTrue(comparison.isGoodMatch)
    }

    @Test
    fun `sandhi rise followed by a low dip and neutral ending matches across voices`() {
        // 你好吗: surface ní hǎo ma, not the dictionary sequence of two full third tones.
        val surface = linearSweepFrames(130f, 180f, 12) + linearSweepFrames(145f, 110f, 8) +
            linearSweepFrames(110f, 150f, 8) + linearSweepFrames(143f, 140f, 6)
        val reference = PitchContourAnalyzer.normalize(surface)
        val learner = PitchContourAnalyzer.normalize(surface.map { it.copy(pitchHz = it.pitchHz * 1.6f) })
        val result = requireNotNull(PitchContourAnalyzer.compare(learner, reference))
        assertTrue(result.isGoodMatch)
        assertEquals(ToneOutcome.SHAPE_ONLY, result.outcome)
        val flat = PitchContourAnalyzer.normalize(linearSweepFrames(140f, 140f, 32))
        val mismatch = requireNotNull(PitchContourAnalyzer.compare(flat, reference))
        assertEquals(ToneOutcome.SHAPE_MISMATCH, mismatch.outcome)
        assertFalse(mismatch.diagnosis.contains("third tone", ignoreCase = true))
    }

    @Test
    fun `brief sparse noisy and mostly creaky clips abstain on either side`() {
        val clear = PitchContourAnalyzer.normalize(linearSweepFrames(240f, 150f, 24))
        val sparse = List(80) { i -> PitchFrame(i * 16, 160f, if (i % 5 == 0) 0.9f else 0.1f) }
        val noisy = List(24) { i -> PitchFrame(i * 16, if (i % 2 == 0) 150f else 210f, 0.95f) }
        val noisyAcrossGaps = List(48) { i ->
            PitchFrame(i * 16, if (i % 4 == 0) 150f else 210f, if (i % 2 == 0) 0.95f else 0.1f)
        }
        val fry = linearSweepFrames(230f, 220f, 14) + linearSweepFrames(90f, 85f, 10)
        val samples = listOf(
            linearSweepFrames(160f, 150f, 5) to "too_few_voiced",
            sparse to "sparse_voicing",
            noisy to "unstable_pitch",
            noisyAcrossGaps to "unstable_pitch",
            fry to "octave_noise",
        )
        for ((frames, reason) in samples) {
            val uncertain = PitchContourAnalyzer.normalize(frames)
            assertFalse(uncertain.isReliable)
            assertEquals(reason, uncertain.abstentionReason)
            assertNull(PitchContourAnalyzer.compare(uncertain, clear))
            assertNull(PitchContourAnalyzer.compare(clear, uncertain))
        }
        val invalid = clear.copy(points = clear.points + Float.NaN)
        assertNull(PitchContourAnalyzer.compare(invalid, clear))
        assertNull(PitchContourAnalyzer.compare(clear, invalid))
    }

    @Test
    fun `silent padding around one clear utterance does not dilute voiced support`() {
        val silence = List(100) { PitchFrame(it * 16, 0f, 0f) }
        val spoken = linearSweepFrames(210f, 140f, 18)
        val padded = PitchContourAnalyzer.normalize(silence + spoken + silence)
        assertTrue(padded.isReliable)
        assertEquals(spoken.size, padded.voicedFrameCount)
        assertEquals(PitchContourAnalyzer.normalize(spoken).points, padded.points)
    }

    @Test
    fun `calibration needs at least three usable clips from one voice and a wide enough range`() {
        val first = linearSweepFrames(110f, 130f, 24)
        val second = linearSweepFrames(130f, 160f, 24)
        val third = linearSweepFrames(160f, 190f, 24)
        val unreliable = linearSweepFrames(350f, 420f, 4)
        val selected = PitchContourAnalyzer.calibrate(listOf(first, second, unreliable))
        assertEquals(2, selected.usableClipCount)
        assertNull(selected.boundsHz)

        val varied = PitchContourAnalyzer.calibrate(listOf(first, second, third, unreliable))
        assertEquals(3, varied.usableClipCount)
        val bounds = requireNotNull(varied.boundsHz)
        assertTrue(bounds.first in 110f..120f)
        assertTrue(bounds.second in 180f..190f)

        val narrow = PitchContourAnalyzer.calibrate(listOf(first, first, first))
        assertNull(narrow.boundsHz)
        val flat = PitchContourAnalyzer.normalize(first, speakerMinHz = 110f, speakerMaxHz = 130f)
        val calibrated = PitchContourAnalyzer.normalize(third, bounds.first, bounds.second)
        assertTrue(flat.usedSpanFloor)
        assertNull(requireNotNull(PitchContourAnalyzer.compare(flat, calibrated)).registerShift)
        assertNull(requireNotNull(PitchContourAnalyzer.compare(calibrated, flat)).registerShift)
    }

    private fun linearSweepFrames(startHz: Float, endHz: Float, count: Int): List<PitchFrame> =
        List(count) { i ->
            val frac = i.toFloat() / (count - 1).coerceAtLeast(1).toFloat()
            PitchFrame(
                timeMs = i * 16,
                pitchHz = startHz + (endHz - startHz) * frac,
                confidence = 0.92f,
            )
        }
}
