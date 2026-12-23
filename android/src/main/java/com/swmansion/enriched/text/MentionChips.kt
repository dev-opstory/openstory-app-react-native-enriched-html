package com.swmansion.enriched.text

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.Spannable
import android.text.Spanned
import com.swmansion.enriched.text.spans.EnrichedTextMentionSpan
import com.swmansion.enriched.textinput.utils.HashtagChips

/**
 * OpenStory: hashtags in a community post body drawn as chips in the viewer.
 *
 * The app decides which tokens are hashtags (only the ones the server indexed) and
 * marks them as `<mention indicator="#" chip="1">`, so a tap reports through
 * `onMentionPress`. The text stays `#tag`, which is what a selection copies. The chip
 * itself is the composer's ([HashtagChips]).
 */
object MentionChips {
  private const val INDICATOR = "#"
  private const val CHIP_ATTRIBUTE = "chip"

  /**
   * How much of the screen a tag may fill and still wrap whole; a wider one breaks
   * inside. The view has no width yet when the spans are set, hence the screen's.
   */
  private const val MAX_WHOLE_WIDTH_RATIO = 0.7f
  private val PRESSED_COLOR = Color.parseColor("#CCD1E1")
  private val MENTION_TAG = Regex("</?mention[^>]*>")

  private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
  private val rect = RectF()

  private fun chipSpans(text: Spanned): List<EnrichedTextMentionSpan> =
    text
      .getSpans(0, text.length, EnrichedTextMentionSpan::class.java)
      .filter { it.getIndicator() == INDICATOR && it.getAttributes().containsKey(CHIP_ATTRIBUTE) }
      .sortedBy { text.getSpanStart(it) }

  fun hasChips(text: CharSequence?): Boolean = text is Spanned && chipSpans(text).isNotEmpty()

  /** The selection [start]..[end] widened to take in every chip it cuts through. */
  fun expandToChips(
    text: Spanned,
    start: Int,
    end: Int,
  ): Pair<Int, Int> {
    var first = start
    var last = end
    for (span in chipSpans(text)) {
      val chipStart = text.getSpanStart(span)
      val chipEnd = text.getSpanEnd(span)
      if (chipStart >= end || chipEnd <= start) continue
      first = minOf(first, chipStart)
      last = maxOf(last, chipEnd)
    }
    return first to last
  }

  /** Adds the chips' spans. The view and its measurement both call this, or the box would not fit. */
  fun apply(
    context: Context,
    text: Spannable,
    paint: Paint,
    typeface: Typeface?,
    allowFontScaling: Boolean,
  ) {
    val tokens =
      chipSpans(text)
        .map { text.getSpanStart(it) until text.getSpanEnd(it) }
        .filter { !it.isEmpty() }
    if (tokens.isEmpty()) return
    val metrics = context.resources.displayMetrics
    HashtagChips.applySpans(
      text,
      HashtagChips.chipsFor(tokens, text),
      paint,
      HashtagChips.chipTypeface(typeface, context.assets),
      metrics.density,
      allowFontScaling,
      maxWholeWidth = metrics.widthPixels * MAX_WHOLE_WIDTH_RATIO,
    )
  }

  /** Draws the pills in layout coordinates; call before the text is drawn. */
  fun draw(
    canvas: Canvas,
    text: Spanned,
    layout: Layout,
    density: Float,
  ) {
    val spans = chipSpans(text)
    if (spans.isEmpty()) return
    val chips = HashtagChips.chipsFor(spans.map { text.getSpanStart(it) until text.getSpanEnd(it) }, text)
    val height = HashtagChips.CHIP_HEIGHT * density
    val gap = HashtagChips.TEXT_GAP * density

    chips.forEachIndexed { index, chip ->
      fillPaint.color = if (spans[index].isPressed) PRESSED_COLOR else HashtagChips.CHIP_COLOR
      val firstLine = layout.getLineForOffset(chip.start)
      val lastLine = layout.getLineForOffset(chip.end - 1)
      // A tag too long for one line wraps, so a chip can have several pieces.
      for (line in firstLine..lastLine) {
        val left =
          if (line == firstLine) {
            layout.getPrimaryHorizontal(chip.start) + if (chip.textBefore) gap else 0f
          } else {
            layout.getLineLeft(line)
          }
        val right =
          when {
            line < lastLine -> layout.getLineRight(line)
            layout.getLineForOffset(chip.end) == line -> layout.getPrimaryHorizontal(chip.end)
            else -> layout.getLineRight(line)
          } - if (line == lastLine && chip.textAfter) gap else 0f
        val middle = (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f
        val top = middle - height / 2 + HashtagChips.PILL_OFFSET_Y * density
        rect.set(left, top, right, top + height)
        canvas.drawRoundRect(rect, height / 2, height / 2, fillPaint)
      }
    }
  }

  /**
   * A chip's mention only marks it for drawing. Copied, a hashtag is plain `#tag`
   * text, or pasting it into an editor would insert a mention.
   */
  fun stripFromHtml(html: String): String = html.replace(MENTION_TAG, "")
}
