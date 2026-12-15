package com.lix.app.domain.model

/**
 * Single frame of fundamental frequency (F0) estimated from 16 kHz mono audio (16 ms hop).
 */
data class PitchFrame(
    val timeMs: Int,
    val pitchHz: Float,
    val confidence: Float,
)

/**
 * Pitch trajectory on a Chao 1.0..5.0 grid for the overlay. When speaker bounds are available,
 * [utterancePoints] keeps the shape comparison on an utterance-relative grid for both speakers.
 *
 * [usedSpanFloor] means the overlay uses a widened utterance span to avoid amplifying jitter.
 * A flat contour can still show shape, but its position cannot establish relative pitch height.
 */
data class NormalizedContour(
    val points: List<Float>,
    val minHz: Float,
    val maxHz: Float,
    val voicedFrameCount: Int,
    val usedSpanFloor: Boolean = false,
    val hasSpeakerBounds: Boolean = false,
    val abstentionReason: String? = null,
    internal val utterancePoints: List<Float>? = null,
) {
    val isReliable: Boolean
        get() = abstentionReason == null &&
            voicedFrameCount >= MIN_VOICED_FRAMES &&
            points.size >= MIN_RELIABLE_POINTS &&
            points.all { it in 1f..5f } &&
            (utterancePoints == null || utterancePoints.size == points.size && utterancePoints.all { it in 1f..5f })

    companion object {
        const val MIN_RELIABLE_POINTS = 6
        const val MIN_VOICED_FRAMES = 8
    }
}

enum class ToneOutcome {
    SHAPE_MISMATCH,
    SHAPE_ONLY,
    HEIGHT_DIFFERENCE,
    AGREEMENT,
}

/**
 * Whole-phrase pitch comparison. [registerShift] is learner minus reference in Chao units,
 * or null without comparable speaker ranges. Height is advisory, never a pronunciation grade.
 */
data class ToneComparisonResult(
    val userContour: NormalizedContour,
    val nativeContour: NormalizedContour,
    val shapeError: Float,
    val registerShift: Float?,
    val diagnosis: String,
    val outcome: ToneOutcome,
) {
    /** A shape match can still have an advisory height difference. */
    val isGoodMatch: Boolean get() = outcome != ToneOutcome.SHAPE_MISMATCH
}

/**
 * Buffered 16 kHz mono PCM clip of one learner turn during a live call.
 */
data class RecordedTurnClip(
    val itemId: String,
    val targetScript: String,
    val sandhiPhonetic: String,
    val gloss: String,
    val orthographyNote: String,
    val userTranscript: String,
    val onsetMs: Int,
    val hadErrorOrRetry: Boolean,
    val pcm16kBytes: ByteArray,
    val turnEntryId: Long? = null,
    val contourComparable: Boolean = true,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RecordedTurnClip) return false
        return itemId == other.itemId &&
            targetScript == other.targetScript &&
            sandhiPhonetic == other.sandhiPhonetic &&
            gloss == other.gloss &&
            orthographyNote == other.orthographyNote &&
            userTranscript == other.userTranscript &&
            onsetMs == other.onsetMs &&
            hadErrorOrRetry == other.hadErrorOrRetry &&
            turnEntryId == other.turnEntryId &&
            contourComparable == other.contourComparable &&
            pcm16kBytes.contentEquals(other.pcm16kBytes)
    }

    override fun hashCode(): Int {
        var result = itemId.hashCode()
        result = 31 * result + targetScript.hashCode()
        result = 31 * result + sandhiPhonetic.hashCode()
        result = 31 * result + gloss.hashCode()
        result = 31 * result + orthographyNote.hashCode()
        result = 31 * result + userTranscript.hashCode()
        result = 31 * result + onsetMs
        result = 31 * result + hadErrorOrRetry.hashCode()
        result = 31 * result + (turnEntryId?.hashCode() ?: 0)
        result = 31 * result + contourComparable.hashCode()
        result = 31 * result + pcm16kBytes.contentHashCode()
        return result
    }
}

/**
 * Post-call Replay & Fix card state pairing a learner's captured turn with a cached native
 * reference clip and normalized Chao 1-5 pitch contour comparison.
 */
data class ReplayFixItem(
    val itemId: String,
    val targetScript: String,
    val sandhiPhonetic: String,
    val gloss: String,
    val orthographyNote: String = "",
    val reasonLabel: String,
    val userPcm16k: ByteArray,
    val nativeWavBytes: ByteArray? = null,
    val nativeVoiceName: String = "",
    val comparison: ToneComparisonResult? = null,
    val isLoadingNative: Boolean = false,
    val nativeError: String = "",
    val isRecordingRetry: Boolean = false,
    val hasRetried: Boolean = false,
    val contourComparable: Boolean = true,
    val isAnalyzingPitch: Boolean = false,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ReplayFixItem) return false
        return itemId == other.itemId &&
            targetScript == other.targetScript &&
            sandhiPhonetic == other.sandhiPhonetic &&
            gloss == other.gloss &&
            orthographyNote == other.orthographyNote &&
            reasonLabel == other.reasonLabel &&
            userPcm16k.contentEquals(other.userPcm16k) &&
            (nativeWavBytes?.contentEquals(other.nativeWavBytes) ?: (other.nativeWavBytes == null)) &&
            nativeVoiceName == other.nativeVoiceName &&
            comparison == other.comparison &&
            isLoadingNative == other.isLoadingNative &&
            nativeError == other.nativeError &&
            isRecordingRetry == other.isRecordingRetry &&
            hasRetried == other.hasRetried &&
            contourComparable == other.contourComparable &&
            isAnalyzingPitch == other.isAnalyzingPitch
    }

    override fun hashCode(): Int {
        var result = itemId.hashCode()
        result = 31 * result + targetScript.hashCode()
        result = 31 * result + sandhiPhonetic.hashCode()
        result = 31 * result + gloss.hashCode()
        result = 31 * result + orthographyNote.hashCode()
        result = 31 * result + reasonLabel.hashCode()
        result = 31 * result + userPcm16k.contentHashCode()
        result = 31 * result + (nativeWavBytes?.contentHashCode() ?: 0)
        result = 31 * result + nativeVoiceName.hashCode()
        result = 31 * result + (comparison?.hashCode() ?: 0)
        result = 31 * result + isLoadingNative.hashCode()
        result = 31 * result + nativeError.hashCode()
        result = 31 * result + isRecordingRetry.hashCode()
        result = 31 * result + hasRetried.hashCode()
        result = 31 * result + contourComparable.hashCode()
        result = 31 * result + isAnalyzingPitch.hashCode()
        return result
    }
}
