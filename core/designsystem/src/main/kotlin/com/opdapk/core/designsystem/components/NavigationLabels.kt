package com.opdapk.core.designsystem.components

/**
 * The shell's navigation labels live in narrow slots: the bottom bar splits the window between its
 * items and the navigation rail is a fixed 80 dp wide. A label that does not fit its slot wraps to
 * two lines and is cut, because the bar's height belongs to the icon. The shell therefore shows a
 * label only when its measured single line fits; otherwise the icon keeps the area's name as its
 * spoken description and the top bar still says which area is open.
 */
object OpdNavigationLabels {
    /** The rail's fixed width: the narrowest slot a navigation-suite item ever gets. */
    const val NARROWEST_SLOT_DP = 80f

    /** Breathing room on both sides of a label inside its slot. */
    const val LABEL_GUTTER_DP = 8f

    /**
     * The slot an item's label gets: a fair share of the window, never wider than the rail, since
     * a wider window may choose the rail instead of the bar and the same label must fit both.
     */
    fun slotWidthDp(windowWidthDp: Int, itemCount: Int): Float {
        val share = if (itemCount <= 0) {
            NARROWEST_SLOT_DP
        } else {
            windowWidthDp.toFloat() / itemCount
        }
        return minOf(share, NARROWEST_SLOT_DP)
    }

    /** A measured single line fits when it stays inside the slot minus its gutters. */
    fun fits(measuredWidthPx: Float, slotWidthPx: Float, gutterPx: Float): Boolean =
        measuredWidthPx > 0f && measuredWidthPx <= slotWidthPx - gutterPx
}
