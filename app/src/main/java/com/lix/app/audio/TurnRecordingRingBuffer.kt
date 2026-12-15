package com.lix.app.audio

import com.lix.app.domain.model.RecordedTurnClip
import com.lix.app.domain.model.ReplayFixItem
import java.util.Locale

/**
 * Thread-safe bounded ring buffer retaining the most recent [capacity] learner spoken turns
 * (16 kHz mono PCM, default 6 turns <= ~1.5 MB) for post-call Replay & Fix acoustic review.
 */
class TurnRecordingRingBuffer(
    private val capacity: Int = DEFAULT_CAPACITY,
) {
    private data class SequencedClip(
        val sequence: Long,
        val clip: RecordedTurnClip,
    ) {
        val needsReview: Boolean get() = clip.hadErrorOrRetry || !clip.contourComparable
    }

    private val lock = Any()
    private val clips = ArrayDeque<SequencedClip>(capacity)
    private var nextSequence = 1L

    fun record(clip: RecordedTurnClip) {
        if (clip.pcm16kBytes.isEmpty() ||
            (clip.contourComparable && clip.pcm16kBytes.size < TurnAudioBuffer.MIN_AUDITABLE_BYTES)
        ) return
        synchronized(lock) {
            if (clips.size >= capacity) {
                clips.removeFirst()
            }
            clips.addLast(SequencedClip(sequence = nextSequence++, clip = clip))
        }
    }

    /**
     * Retroactively flags a recorded turn as errored after an async Tier-2 audit.
     * Requires an exact [turnEntryId] and [itemId] so a delayed or unbound audit cannot flag
     * a subsequent clean retry of the same item.
     */
    fun markTurnAsError(turnEntryId: Long?, itemId: String) {
        if (turnEntryId == null) return
        synchronized(lock) {
            for (i in clips.lastIndex downTo 0) {
                val entry = clips[i]
                if (entry.clip.turnEntryId == turnEntryId && entry.clip.itemId == itemId) {
                    if (!entry.clip.hadErrorOrRetry) {
                        clips[i] = entry.copy(clip = entry.clip.copy(hadErrorOrRetry = true))
                    }
                    return
                }
            }
        }
    }

    fun snapshot(): List<RecordedTurnClip> = synchronized(lock) { clips.map { it.clip } }

    fun clear() {
        synchronized(lock) {
            clips.clear()
            nextSequence = 1L
        }
    }

    /**
     * Selects up to [maxCount] highest-impact clips for the post-call Replay & Fix card,
     * prioritizing caught errors/retries, then hesitant recalls (> 3 s), then the most recent turn.
     */
    fun selectReplayFixItems(maxCount: Int = DEFAULT_MAX_REPLAY_ITEMS): List<ReplayFixItem> {
        val all = synchronized(lock) { clips.toList() }
        if (all.isEmpty()) return emptyList()

        // Deduplicate by itemId, preferring any errored attempt, otherwise the latest clip for that item.
        val byItem = LinkedHashMap<String, SequencedClip>()
        for (entry in all) {
            val prev = byItem[entry.clip.itemId]
            if (prev == null || entry.needsReview || !prev.needsReview) {
                byItem[entry.clip.itemId] = entry
            }
        }

        return byItem.values
            .sortedWith(
                compareByDescending<SequencedClip> { it.needsReview }
                    .thenByDescending { it.clip.onsetMs > HESITATION_THRESHOLD_MS }
                    .thenByDescending { it.sequence },
            )
            .take(maxCount)
            .map { entry ->
                val clip = entry.clip
                val reason = when {
                    !clip.contourComparable -> "Missing syllable"
                    clip.hadErrorOrRetry -> "Slip or retry caught"
                    clip.onsetMs > HESITATION_THRESHOLD_MS -> String.format(
                        Locale.US,
                        "Slow recall (%.1fs)",
                        clip.onsetMs / 1000.0,
                    )
                    else -> "Tone contour check"
                }
                ReplayFixItem(
                    itemId = clip.itemId,
                    targetScript = clip.targetScript,
                    sandhiPhonetic = clip.sandhiPhonetic,
                    gloss = clip.gloss,
                    orthographyNote = clip.orthographyNote,
                    reasonLabel = reason,
                    userPcm16k = clip.pcm16kBytes,
                    isLoadingNative = true,
                    contourComparable = clip.contourComparable,
                )
            }
    }

    companion object {
        const val DEFAULT_CAPACITY = 6
        const val DEFAULT_MAX_REPLAY_ITEMS = 2
        private const val HESITATION_THRESHOLD_MS = 3_000
    }
}
