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
    )

    private val lock = Any()
    private val clips = ArrayDeque<SequencedClip>(capacity)
    private var nextSequence = 1L

    fun record(clip: RecordedTurnClip) {
        if (clip.pcm16kBytes.size < TurnAudioBuffer.MIN_AUDITABLE_BYTES) return
        synchronized(lock) {
            if (clips.size >= capacity) {
                clips.removeFirst()
            }
            clips.addLast(SequencedClip(sequence = nextSequence++, clip = clip))
        }
    }

    /**
     * Retroactively flags a recorded turn as errored after an async Tier-2 audit.
     * Matches [turnEntryId] exactly when available so a delayed audit for Turn 1 never flags
     * a subsequent clean retry of the same [itemId].
     */
    fun markTurnAsError(turnEntryId: Long?, itemId: String) {
        synchronized(lock) {
            if (turnEntryId != null) {
                for (i in clips.lastIndex downTo 0) {
                    if (clips[i].clip.turnEntryId == turnEntryId) {
                        clips[i] = clips[i].copy(clip = clips[i].clip.copy(hadErrorOrRetry = true))
                        return
                    }
                }
                return
            }
            for (i in clips.lastIndex downTo 0) {
                if (clips[i].clip.itemId == itemId) {
                    clips[i] = clips[i].copy(clip = clips[i].clip.copy(hadErrorOrRetry = true))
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
            if (prev == null || entry.clip.hadErrorOrRetry || !prev.clip.hadErrorOrRetry) {
                byItem[entry.clip.itemId] = entry
            }
        }

        return byItem.values
            .sortedWith(
                compareByDescending<SequencedClip> { it.clip.hadErrorOrRetry }
                    .thenByDescending { it.clip.onsetMs > HESITATION_THRESHOLD_MS }
                    .thenByDescending { it.sequence },
            )
            .take(maxCount)
            .map { entry ->
                val clip = entry.clip
                val reason = when {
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
                )
            }
    }

    companion object {
        const val DEFAULT_CAPACITY = 6
        const val DEFAULT_MAX_REPLAY_ITEMS = 2
        private const val HESITATION_THRESHOLD_MS = 3_000
    }
}
