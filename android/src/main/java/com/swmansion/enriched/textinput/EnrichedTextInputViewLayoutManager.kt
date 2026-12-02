package com.swmansion.enriched.textinput

import com.facebook.react.bridge.Arguments

class EnrichedTextInputViewLayoutManager(
  private val view: EnrichedTextInputView,
) {
  private var forceHeightRecalculationCounter: Int = 0
  private var pendingHeightUpdate = false

  fun invalidateLayout() {
    val text = view.text
    val paint = view.paint
    // `TextView` draws the hint only while the text is empty; measure it on the same terms.
    val hint = if (text.isNullOrEmpty()) view.hint else null

    val needUpdate = MeasurementStore.store(view.id, text, paint, hint)
    if (!needUpdate) return

    pendingHeightUpdate = true
    flushPendingHeightUpdate()
  }

  /**
   * OpenStory: Fabric applies the initial props (and with them `defaultValue`) before it
   * hands the view its state wrapper. A height change measured then could not reach Yoga,
   * and the store already held the new size, so later checks saw nothing to update. A
   * post opened for editing kept the height `initialMeasure` gave its default value, which
   * has no hashtag chips: every chip line's extra height was cut off the bottom. The view
   * manager calls this again once the wrapper arrives.
   */
  fun flushPendingHeightUpdate() {
    if (!pendingHeightUpdate) return
    val stateWrapper = view.stateWrapper ?: return
    pendingHeightUpdate = false

    val counter = forceHeightRecalculationCounter
    forceHeightRecalculationCounter++
    val state = Arguments.createMap()
    state.putInt("forceHeightRecalculationCounter", counter)
    stateWrapper.updateState(state)
  }

  fun releaseMeasurementStore() {
    MeasurementStore.release(view.id)
  }
}
