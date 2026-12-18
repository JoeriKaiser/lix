package com.lix.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lix.app.domain.model.Speaker
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.model.TranscriptEntry
import com.lix.app.phonetics.AnnotatedSegment
import com.lix.app.phonetics.MandarinPhoneticsEngine
import com.lix.app.phonetics.MandarinSyllable
import com.lix.app.phonetics.MandarinWord
import com.lix.app.ui.theme.LixColors

/**
 * Audio-first progressive script renderer.
 *
 * - Masks tutor speech while streaming (and during active calls until tapped) so the ear decodes first.
 * - Splits mixed English/French text into inline words and Mandarin into CC-CEDICT word-level chips
 *   with attached trailing punctuation so mixed bubbles wrap cleanly without orphan symbols.
 * - Renders explicit 5-level Chao pitch contour glyphs above tone-marked Pinyin (Godfroid et al. 2017)
 *   and inline Bassetti (2007) omitted-vowel warnings.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProgressiveTranscriptContent(
    entry: TranscriptEntry,
    language: TargetLanguage,
    displayMode: ScriptDisplayMode,
    maskTutorText: Boolean,
    phonetics: MandarinPhoneticsEngine,
    onPeek: () -> Unit,
) {
    var peeked by rememberSaveable(entry.id) { mutableStateOf(false) }

    val shouldMask = maskTutorText &&
        entry.speaker == Speaker.TUTOR &&
        !peeked

    if (shouldMask) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button) {
                    peeked = true
                    onPeek()
                }
                .padding(horizontal = 14.dp, vertical = 14.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.GraphicEq,
                contentDescription = null,
                tint = if (entry.isFinal) LixColors.Jade else LixColors.Amber,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            val peekPrompt = if (language == TargetLanguage.MANDARIN) {
                "Tap to peek Pinyin"
            } else {
                "Tap to peek transcript"
            }
            Text(
                text = if (entry.isFinal) peekPrompt else "Listen first · tap to peek",
                style = MaterialTheme.typography.bodyMedium,
                color = LixColors.TextSecondary,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = Icons.Rounded.Visibility,
                contentDescription = "Peek transcript",
                tint = LixColors.Jade,
                modifier = Modifier.size(16.dp),
            )
        }
        return
    }

    if (language != TargetLanguage.MANDARIN || !phonetics.containsHanzi(entry.text) || displayMode == ScriptDisplayMode.HANZI_ONLY) {
        Text(
            text = entry.text,
            style = MaterialTheme.typography.bodyLarge,
            color = LixColors.TextPrimary,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        )
        return
    }

    val cleanedText = remember(entry.text, phonetics) { sanitizeMandarinDisplayText(entry.text, phonetics) }
    val segments = remember(cleanedText) { phonetics.annotate(cleanedText) }
    val warnings = remember(segments) {
        segments.filterIsInstance<AnnotatedSegment.MandarinRun>()
            .flatMap { it.warnings }
            .distinct()
    }

    val spokenDescription = remember(segments, warnings, entry.speaker) {
        val body = segments.joinToString(" ") { segment ->
            when (segment) {
                is AnnotatedSegment.PlainText -> segment.text.trim()
                is AnnotatedSegment.MandarinRun -> segment.words.joinToString(" ") { w ->
                    "${w.surfacePinyin} (${w.hanzi})${w.trailingPunctuation}"
                }
            }
        }.replace(Regex("\\s+"), " ").trim()
        val note = warnings.firstOrNull()?.takeIf { entry.speaker == Speaker.TUTOR }
        if (note != null) "$body. Pronunciation note: $note" else body
    }

    Column(
        modifier = Modifier
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .clearAndSetSemantics { contentDescription = spokenDescription },
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            segments.forEach { segment ->
                when (segment) {
                    is AnnotatedSegment.PlainText -> {
                        val tokens = segment.text
                            .replace("\n", " ")
                            .split(Regex("\\s+"))
                            .filter { it.isNotEmpty() }
                        tokens.forEach { word ->
                            Text(
                                text = word,
                                style = MaterialTheme.typography.bodyLarge,
                                color = LixColors.TextPrimary,
                                modifier = Modifier
                                    .align(Alignment.CenterVertically)
                                    .padding(vertical = 2.dp),
                            )
                        }
                    }

                    is AnnotatedSegment.MandarinRun -> {
                        segment.words.forEach { word ->
                            MandarinWordChip(
                                word = word,
                                showHanziProminent = displayMode == ScriptDisplayMode.RUBY,
                                modifier = Modifier.align(Alignment.CenterVertically),
                            )
                        }
                    }
                }
            }
        }

        if (warnings.isNotEmpty() && entry.speaker == Speaker.TUTOR) {
            Text(
                text = warnings.first(),
                style = MaterialTheme.typography.labelMedium,
                color = LixColors.Amber,
            )
        }
    }
}

@Composable
private fun MandarinWordChip(
    word: MandarinWord,
    showHanziProminent: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.Bottom,
        modifier = modifier,
    ) {
        Surface(
            color = LixColors.Background.copy(alpha = 0.65f),
            shape = RoundedCornerShape(10.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
            ) {
                word.syllables.forEach { syllable ->
                    MandarinSyllableChip(
                        syllable = syllable,
                        showHanziProminent = showHanziProminent,
                    )
                }
            }
        }
        if (word.trailingPunctuation.isNotEmpty()) {
            Text(
                text = word.trailingPunctuation,
                style = MaterialTheme.typography.bodyLarge,
                color = LixColors.TextSecondary,
                modifier = Modifier.padding(start = 2.dp, bottom = 2.dp),
            )
        }
    }
}

@Composable
private fun MandarinSyllableChip(
    syllable: MandarinSyllable,
    showHanziProminent: Boolean,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        ToneContourGlyph(
            tone = syllable.surfaceTone,
            isHalfThird = syllable.isHalfThird,
            color = if (syllable.surfaceTone != syllable.baseTone) LixColors.Amber else LixColors.Jade,
        )
        Spacer(modifier = Modifier.height(1.dp))
        if (showHanziProminent) {
            Text(
                text = syllable.surfacePinyin,
                fontSize = 11.sp,
                color = LixColors.Jade,
            )
            Text(
                text = syllable.hanzi,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                color = LixColors.TextPrimary,
            )
        } else {
            Text(
                text = syllable.surfacePinyin,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = LixColors.TextPrimary,
            )
            Text(
                text = syllable.hanzi,
                fontSize = 11.sp,
                color = LixColors.TextSecondary,
            )
        }
    }
}

/**
 * Minimal Chao 5-level pitch contour glyph (22x10 dp) rendered directly above each Mandarin syllable.
 */
@Composable
private fun ToneContourGlyph(
    tone: Int,
    isHalfThird: Boolean,
    color: Color,
) {
    Canvas(modifier = Modifier.size(width = 22.dp, height = 10.dp)) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)

        when (tone) {
            1 -> {
                drawLine(color = color, start = Offset(2f, h * 0.18f), end = Offset(w - 2f, h * 0.18f), strokeWidth = stroke.width, cap = StrokeCap.Round)
            }
            2 -> {
                drawLine(color = color, start = Offset(2f, h * 0.65f), end = Offset(w - 2f, h * 0.16f), strokeWidth = stroke.width, cap = StrokeCap.Round)
            }
            3 -> {
                val path = Path()
                if (isHalfThird) {
                    path.moveTo(2f, h * 0.62f)
                    path.lineTo(w - 2f, h * 0.90f)
                } else {
                    path.moveTo(2f, h * 0.60f)
                    path.lineTo(w * 0.48f, h * 0.92f)
                    path.lineTo(w - 2f, h * 0.35f)
                }
                drawPath(path = path, color = color, style = stroke)
            }
            4 -> {
                drawLine(color = color, start = Offset(2f, h * 0.15f), end = Offset(w - 2f, h * 0.90f), strokeWidth = stroke.width, cap = StrokeCap.Round)
            }
            else -> {
                drawCircle(color = color.copy(alpha = 0.55f), radius = 1.6.dp.toPx(), center = Offset(w / 2f, h * 0.55f))
            }
        }
    }
}

private val QUOTED_HANZI_REGEX = Regex("[\"“”]([\\u4E00-\\u9FFF\\u3400-\\u4DBF，。！？、]+)[\"“”]")
private val PAREN_AFTER_HANZI_REGEX =
    Regex("([\\u4E00-\\u9FFF\\u3400-\\u4DBF])\\s*\\(([^()]{1,40})\\)")
private val PINYIN_ONLY_PAREN_REGEX =
    Regex("^[A-Za-z0-5āáǎàēéěèīíǐìōóǒòūúǔùǖǘǚǜü\\s'’]+$")
private val PINYIN_TONE_MARKER_REGEX =
    Regex("[āáǎàēéěèīíǐìōóǒòūúǔùǖǘǚǜü]|[A-Za-z]+[1-5](?:\\b|(?=[A-Za-z]))")

/**
 * Removes quotes wrapping Hanzi runs (the word chip already delimits them, preventing orphan quotes)
 * and strips redundant inline parenthetical Pinyin after Hanzi while preserving English/French glosses.
 */
internal fun sanitizeMandarinDisplayText(
    text: String,
    phonetics: MandarinPhoneticsEngine? = null,
): String {
    val unquoted = QUOTED_HANZI_REGEX.replace(text, "$1")
    return PAREN_AFTER_HANZI_REGEX.replace(unquoted) { match ->
        val hanzi = match.groupValues[1]
        val inner = match.groupValues[2].trim()
        val isRedundantPinyin = inner.isNotEmpty() &&
            PINYIN_ONLY_PAREN_REGEX.matches(inner) &&
            PINYIN_TONE_MARKER_REGEX.containsMatchIn(inner) &&
            (phonetics == null || phonetics.isPinyinText(inner))
        if (isRedundantPinyin) hanzi else match.value
    }
}
