package com.lix.app.phonetics

import com.lix.app.domain.model.PitchFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
        assertTrue("Correct Tone 1 must not falsely fail register check: ${comparison.diagnosis}", comparison.isGoodMatch)
        assertEquals(0f, comparison.registerShift, 0.001f)
    }

    @Test
    fun `deliberate flat Tone 1 against falling Tone 4 flags a contour mismatch with actionable diagnosis`() {
        val flatTone1 = linearSweepFrames(startHz = 165f, endHz = 164f, count = 20)
        val fallingTone4 = linearSweepFrames(startHz = 290f, endHz = 175f, count = 20)

        val userContour = PitchContourAnalyzer.normalize(flatTone1, speakerMinHz = 105f, speakerMaxHz = 175f)
        val nativeContour = PitchContourAnalyzer.normalize(fallingTone4)
        val comparison = requireNotNull(PitchContourAnalyzer.compare(userContour, nativeContour))

        assertFalse("Flat Tone 1 should not pass as falling Tone 4", comparison.isGoodMatch)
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

        assertEquals(0f, comparison.registerShift, 0.001f)
        assertTrue("Expected accurate Tone 4 + neutral contour match, got: $comparison", comparison.isGoodMatch)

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

        assertEquals(0f, comparison.registerShift, 0.001f)
    }

    @Test
    fun `estimateSpeakerBoundsHz extracts P5-P95 across multi-turn frames`() {
        val frames = linearSweepFrames(110f, 190f, 30)
        val bounds = PitchContourAnalyzer.estimateSpeakerBoundsHz(frames)
        assertNotNull(bounds)
        assertTrue(bounds!!.first in 110f..120f)
        assertTrue(bounds.second in 180f..190f)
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
