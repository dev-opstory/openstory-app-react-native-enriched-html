package com.swmansion.enriched.text

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.text.LineBreakConfig
import android.graphics.text.LineBreaker
import android.os.Build
import android.text.Selection
import android.text.Spannable
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.util.AttributeSet
import android.util.Log
import android.util.TypedValue
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.appcompat.widget.AppCompatTextView
import com.facebook.react.bridge.ReactContext
import com.facebook.react.bridge.ReadableMap
import com.facebook.react.common.ReactConstants
import com.facebook.react.uimanager.ViewDefaults
import com.facebook.react.views.scroll.ReactHorizontalScrollView
import com.facebook.react.views.scroll.ReactScrollView
import com.facebook.react.views.text.ReactTypefaceUtils.applyStyles
import com.facebook.react.views.text.ReactTypefaceUtils.parseFontStyle
import com.facebook.react.views.text.ReactTypefaceUtils.parseFontWeight
import com.swmansion.enriched.common.EnrichedConstants
import com.swmansion.enriched.common.EnrichedSpanFlags
import com.swmansion.enriched.common.GumboNormalizer
import com.swmansion.enriched.common.lineBreakSafeLocales
import com.swmansion.enriched.common.parser.EnrichedParser
import com.swmansion.enriched.common.pixelFromSpOrDp
import com.swmansion.enriched.text.spans.EnrichedTextImageSpan
import com.swmansion.enriched.text.spans.interfaces.EnrichedTextClickableSpan
import com.swmansion.enriched.text.spans.interfaces.EnrichedTextSpan
import com.swmansion.enriched.textinput.spans.EnrichedLineHeightSpan
import com.swmansion.enriched.textinput.utils.removeZWS
import kotlin.math.ceil

class EnrichedTextView : AppCompatTextView {
  private var valueDirty = false
  private var value: String? = null
  private var typefaceDirty = false
  private var fontFamily: String? = null
  private var fontStyle: Int = ReactConstants.UNSET
  private var fontWeight: Int = ReactConstants.UNSET
  private var fontSize: Float = EnrichedConstants.TEXT_DEFAULT_FONT_SIZE
  private var fontSizeRaw: Float? = null
  private var lineHeight: Float = 0f
  private var htmlStyleMap: ReadableMap? = null
  var allowFontScaling: Boolean = EnrichedConstants.ALLOW_FONT_SCALING_DEFAULT
    set(value) {
      if (field == value) return
      field = value
      // Invalidate the spannable factory so that it is recreated with the new allowFontScaling value
      cachedSpannableFactory = null
      fontSizeRaw?.let { setFontSize(it) }
      htmlStyleMap?.let { setHtmlStyle(it) }
    }

  private var enrichedStyle: EnrichedTextStyle? = null

  private var cachedSpannableFactory: EnrichedTextSpanFactory? = null
  private val spannableFactory: EnrichedTextSpanFactory
    get() = cachedSpannableFactory ?: EnrichedTextSpanFactory(context.assets, allowFontScaling).also { cachedSpannableFactory = it }

  // We keep the parsedText around so that when an async image finishes loading we can re-call
  // setText with the same instance and force the TextView to rebuild its layout.
  private var parsedText: CharSequence? = null

  var useHtmlNormalizer = false

  constructor(context: Context) : super(context) {
    prepareComponent()
  }

  constructor(context: Context, attrs: AttributeSet) : super(context, attrs) {
    prepareComponent()
  }

  constructor(context: Context, attrs: AttributeSet, defStyleAttr: Int) : super(
    context,
    attrs,
    defStyleAttr,
  ) {
    prepareComponent()
  }

  private fun prepareComponent() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      breakStrategy = LineBreaker.BREAK_STRATEGY_HIGH_QUALITY
    }

    // Break Korean between syllables instead of by phrase; MeasurementStore matches.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      lineBreakWordStyle = LineBreakConfig.LINE_BREAK_WORD_STYLE_NONE
    }
    textLocales = lineBreakSafeLocales()

    setPadding(0, 0, 0, 0)
    setFontSize(EnrichedConstants.TEXT_DEFAULT_FONT_SIZE)
  }

  /**
   * OpenStory: a selectable TextView that was detached (scrolled out of a list and back)
   * stops starting selections until the flag is set again. Same workaround as RN's
   * ReactTextView, which toggles because setting `true` over `true` does nothing.
   */
  override fun onAttachedToWindow() {
    super.onAttachedToWindow()
    if (isTextSelectable) {
      setTextIsSelectable(false)
      setTextIsSelectable(true)
    }
  }

  /**
   * OpenStory: selectable text takes focus when touched, and RN's scroll views answer by
   * scrolling the focused view's top into place, so touching a tall paragraph threw the
   * page away from the finger. Only a touch skips that; keyboard focus still scrolls.
   * The flag has no getter, so it goes back to RN's default.
   */
  override fun requestFocus(
    direction: Int,
    previouslyFocusedRect: Rect?,
  ): Boolean {
    if (!isInTouchMode) return super.requestFocus(direction, previouslyFocusedRect)
    setAncestorsScrollToFocus(false)
    try {
      return super.requestFocus(direction, previouslyFocusedRect)
    } finally {
      setAncestorsScrollToFocus(true)
    }
  }

  private fun setAncestorsScrollToFocus(enabled: Boolean) {
    var ancestor = parent
    while (ancestor != null) {
      when (ancestor) {
        is ReactScrollView -> ancestor.setScrollsChildToFocus(enabled)
        is ReactHorizontalScrollView -> ancestor.setScrollsChildToFocus(enabled)
      }
      ancestor = ancestor.parent
    }
  }

  override fun onDraw(canvas: Canvas) {
    val spanned = text as? Spanned
    val textLayout = layout
    if (spanned != null && textLayout != null) {
      canvas.save()
      canvas.translate(totalPaddingLeft.toFloat(), totalPaddingTop.toFloat())
      MentionChips.draw(canvas, spanned, textLayout, resources.displayMetrics.density)
      canvas.restore()
    }
    super.onDraw(canvas)
  }

  override fun onTouchEvent(event: MotionEvent): Boolean {
    val spanned = text as? Spanned
    val action = event.action

    if (spanned == null || layout == null) {
      return super.onTouchEvent(event)
    }

    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_CANCEL) {
      val x = (event.x - totalPaddingLeft + scrollX).toInt()
      val y = (event.y - totalPaddingTop + scrollY).toInt()

      val line = layout.getLineForVertical(y)
      val off = layout.getOffsetForHorizontal(line, x.toFloat())

      val inLineBounds = x >= layout.getLineLeft(line) && x <= layout.getLineRight(line)
      val links =
        if (inLineBounds) {
          spanned.getSpans(off, off, EnrichedTextClickableSpan::class.java)
        } else {
          emptyArray()
        }

      if (links.isNotEmpty()) {
        val link = links[0]

        when (action) {
          MotionEvent.ACTION_DOWN -> {
            link.isPressed = true
          }

          MotionEvent.ACTION_UP -> {
            // On selectable text a long press starts a selection; it is not a link tap.
            val isSelecting =
              isTextSelectable &&
                (hasSelection() || event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout())
            if (link.isPressed && !isSelecting) {
              link.onClick(this)
              if (!isTextSelectable) performClick()
            }
            link.isPressed = false
          }

          MotionEvent.ACTION_CANCEL -> {
            link.isPressed = false
          }
        }

        invalidate()
        // TextView's own handling is what starts and ends a selection.
        if (isTextSelectable) super.onTouchEvent(event)
        return true
      } else {
        val allSpans = spanned.getSpans(0, spanned.length, EnrichedTextClickableSpan::class.java)
        allSpans.forEach { it.isPressed = false }
        invalidate()
      }
    }

    return super.onTouchEvent(event)
  }

  // Required for accessibility when overriding onTouchEvent.
  override fun performClick(): Boolean {
    super.performClick()
    return true
  }

  /**
   * OpenStory: a hashtag chip is selected whole. It is drawn as one span, so a handle
   * inside it has no real position, and word selection would leave its `#` behind.
   */
  override fun onSelectionChanged(
    selStart: Int,
    selEnd: Int,
  ) {
    super.onSelectionChanged(selStart, selEnd)
    if (selStart < 0 || selStart == selEnd) return
    val spannable = text as? Spannable ?: return
    val start = minOf(selStart, selEnd)
    val end = maxOf(selStart, selEnd)
    val whole = MentionChips.expandToChips(spannable, start, end)
    if (whole.first != start || whole.second != end) {
      Selection.setSelection(spannable, whole.first, whole.second)
    }
  }

  override fun onTextContextMenuItem(id: Int): Boolean {
    when (id) {
      android.R.id.copy -> {
        handleCustomCopy()
        return true
      }
    }
    return super.onTextContextMenuItem(id)
  }

  private fun handleCustomCopy() {
    val start = selectionStart
    val end = selectionEnd
    val spannable = text as Spannable

    if (start < end) {
      val selectedText = spannable.subSequence(start, end) as Spannable
      val html = EnrichedParser.toHtml(selectedText)
      val hasChips = MentionChips.hasChips(selectedText)
      val selectedHtml = (if (hasChips) MentionChips.stripFromHtml(html) else html).replace(EnrichedConstants.ZWS_STRING, "")
      // Still a Spanned when bare: a plain String makes the paste read the HTML instead,
      // which adds line breaks after the paragraph.
      val plainText =
        if (hasChips) SpannableStringBuilder(selectedText.toString()) else SpannableStringBuilder(selectedText)
      // Zero-width spaces only hold up the layout of aligned and empty lines.
      plainText.removeZWS(0, plainText.length)

      val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
      val clip = ClipData.newHtmlText(EnrichedConstants.CLIPBOARD_TAG, plainText, selectedHtml)
      clipboard.setPrimaryClip(clip)
      // Closes the selection toolbar, as TextView's own copy does.
      Selection.setSelection(spannable, end)
    }
  }

  private fun updateValue() {
    val text = value ?: return
    val style = enrichedStyle ?: return
    if (!valueDirty) return

    valueDirty = false

    val parsed = parseText(text, style)
    if (parsed != null) {
      val spanned = applyChips(applyLineHeight(parsed))
      parsedText = spanned
      setText(spanned, BufferType.NORMAL)
      observeAsyncImages()
    } else {
      parsedText = null
      this.text = applyLineHeight(text)
    }
  }

  private fun applyChips(text: CharSequence): CharSequence {
    if (!MentionChips.hasChips(text)) return text
    val spannable = text as? Spannable ?: SpannableString(text)
    MentionChips.apply(context, spannable, paint, typeface, allowFontScaling)
    return spannable
  }

  // The read-only view never had a lineHeight of its own, so prose rendered at the
  // font's natural leading (~1.2x) while the editor honoured the authored metric.
  // Reusing the editor's span keeps a saved document at the height it was composed at.
  private fun applyLineHeight(text: CharSequence): CharSequence {
    if (lineHeight <= 0f) return text

    val spannable = text as? Spannable ?: SpannableString(text)
    spannable
      .getSpans(0, spannable.length, EnrichedLineHeightSpan::class.java)
      .forEach { spannable.removeSpan(it) }
    spannable.setSpan(
      // Chip lines centre their text, so the plain lines beside them do too.
      EnrichedLineHeightSpan(lineHeight, allowFontScaling, centred = MentionChips.hasChips(spannable)),
      0,
      spannable.length,
      Spannable.SPAN_INCLUSIVE_INCLUSIVE,
    )

    return spannable
  }

  private fun parseText(
    text: String,
    style: EnrichedTextStyle,
  ): CharSequence? {
    val isInternalHtml = text.startsWith("<html>") && text.endsWith("</html>")

    if (isInternalHtml) {
      try {
        val parsed = EnrichedParser.fromHtml(text, style, spannableFactory)
        return parsed.trimEnd('\n')
      } catch (e: Exception) {
        Log.e(TAG, "Error parsing HTML: ${e.message}")
        return normalizeHtmlIfNeeded(text, style)
      }
    }

    return normalizeHtmlIfNeeded(text, style)
  }

  private fun normalizeHtmlIfNeeded(
    text: String,
    style: EnrichedTextStyle,
  ): CharSequence? {
    if (!useHtmlNormalizer) return null
    return parseNormalizedHtml(text, style)
  }

  private fun parseNormalizedHtml(
    text: String,
    style: EnrichedTextStyle,
  ): CharSequence? {
    val normalized = GumboNormalizer.normalizeHtml(text) ?: return null

    return try {
      val parsed: Spanned = EnrichedParser.fromHtml(normalized, style, spannableFactory)
      parsed.trimEnd('\n')
    } catch (e: Exception) {
      Log.e(TAG, "Error parsing normalized HTML: ${e.message}")
      null
    }
  }

  private fun observeAsyncImages() {
    val spanned = parsedText as? Spanned ?: return
    val spans = spanned.getSpans(0, spanned.length, EnrichedTextImageSpan::class.java)
    for (span in spans) {
      span.observeAsyncDrawableLoaded {
        // Rebuild the TextView layout with the newly loaded drawable bounds.
        parsedText?.let { setText(it, BufferType.NORMAL) }
      }
    }
  }

  private fun updateTypeface() {
    if (!typefaceDirty) return
    typefaceDirty = false

    val newTypeface = applyStyles(typeface, fontStyle, fontWeight, fontFamily, context.assets)
    typeface = newTypeface
    paint.typeface = newTypeface
  }

  fun setValue(text: String?) {
    value = text
    valueDirty = true
  }

  fun setHtmlStyle(style: ReadableMap?) {
    if (style == null) return

    htmlStyleMap = style
    val enrichedStyle =
      EnrichedTextStyle.fromReadableMap(context as ReactContext, fontSize.toInt(), style, allowFontScaling)
    this.enrichedStyle = enrichedStyle

    val currentText = text ?: return
    if (currentText.isEmpty()) return

    val spannable = SpannableString(currentText)
    val spans = spannable.getSpans(0, spannable.length, EnrichedTextSpan::class.java)
    var modified = false

    for (span in spans) {
      val start = spannable.getSpanStart(span)
      val end = spannable.getSpanEnd(span)
      val flags = spannable.getSpanFlags(span)

      if (start == -1 || end == -1) continue

      spannable.removeSpan(span)
      val newSpan = span.rebuildWithStyle(enrichedStyle)
      spannable.setSpan(newSpan, start, end, EnrichedSpanFlags.forSpan(newSpan, flags))
      modified = true
    }

    if (modified) {
      this.text = spannable
    }
  }

  fun setColor(colorInt: Int?) {
    if (colorInt == null) {
      setTextColor(Color.BLACK)
      return
    }

    setTextColor(colorInt)
  }

  fun setFontSize(size: Float) {
    if (size == 0f) return

    fontSizeRaw = size
    val sizeInt = ceil(pixelFromSpOrDp(size, allowFontScaling))
    fontSize = sizeInt
    setTextSize(TypedValue.COMPLEX_UNIT_PX, sizeInt)
  }

  // Re-parsing is what re-applies the span; the value is not always available yet
  // when the prop lands, so the work is deferred to `afterUpdateTransaction`.
  fun setLineHeight(height: Float) {
    if (height == lineHeight) return

    lineHeight = height
    valueDirty = true
  }

  fun setFontFamily(family: String?) {
    if (family != fontFamily) {
      fontFamily = family
      typefaceDirty = true
    }
  }

  fun setFontWeight(weight: String?) {
    val fontWeight = parseFontWeight(weight)

    if (fontWeight != this.fontWeight) {
      this.fontWeight = fontWeight
      typefaceDirty = true
    }
  }

  fun setFontStyle(style: String?) {
    val fontStyle = parseFontStyle(style)

    if (fontStyle != this.fontStyle) {
      this.fontStyle = fontStyle
      typefaceDirty = true
    }
  }

  fun setSelectionColor(colorInt: Int?) {
    if (colorInt == null) return

    highlightColor = colorInt
  }

  fun setEllipsizeMode(mode: String?) {
    ellipsize =
      when (mode) {
        "tail" -> TextUtils.TruncateAt.END
        "head" -> TextUtils.TruncateAt.START
        "middle" -> TextUtils.TruncateAt.MIDDLE
        "clip" -> null
        else -> TextUtils.TruncateAt.END
      }
  }

  fun setNumberOfLines(lines: Int) {
    maxLines = if (lines == 0) ViewDefaults.NUMBER_OF_LINES else lines
  }

  fun afterUpdateTransaction() {
    updateTypeface()
    updateValue()
  }

  companion object {
    private const val TAG = "EnrichedTextView"
  }
}
