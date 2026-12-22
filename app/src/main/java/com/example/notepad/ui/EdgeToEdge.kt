package com.example.notepad.ui

import android.view.View
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding

/** How much each part of a screen has to give way to the system bars and the keyboard. */
internal data class EdgePadding(val root: Insets, val topBar: Int, val bottomBar: Int)

/**
 * A top or bottom bar takes the inset itself, so its color continues behind the system bar; with no
 * such bar the screen's root does. An open [ime] covers the navigation bar, so its height replaces
 * that inset instead of adding to it, and lifts the whole screen, bottom bar included.
 */
internal fun edgePadding(bars: Insets, ime: Insets, hasTopBar: Boolean, hasBottomBar: Boolean): EdgePadding {
    val keyboardOpen = ime.bottom > bars.bottom
    val rootBottom = when {
        keyboardOpen -> ime.bottom
        hasBottomBar -> 0
        else -> bars.bottom
    }
    return EdgePadding(
        root = Insets.of(bars.left, if (hasTopBar) 0 else bars.top, bars.right, rootBottom),
        topBar = if (hasTopBar) bars.top else 0,
        bottomBar = if (hasBottomBar && !keyboardOpen) bars.bottom else 0
    )
}

/**
 * Keeps this screen (its root view) clear of the system bars, display cutout and keyboard. Since
 * targeting Android 16 the app always draws behind them on Android 15 and up, where the theme's bar
 * colors are ignored too. On older versions the system still does all of this before the app sees
 * any insets, so everything here comes out as 0.
 */
fun View.fitSystemBars(topBar: View? = null, bottomBar: View? = null) {
    val root = this
    val rootPadding = Insets.of(paddingLeft, paddingTop, paddingRight, paddingBottom)
    val topBarPadding = topBar?.paddingTop ?: 0
    val topBarHeight = topBar?.layoutParams?.height ?: 0
    val bottomBarPadding = bottomBar?.paddingBottom ?: 0
    ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
        val padding = edgePadding(
            bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()),
            ime = insets.getInsets(WindowInsetsCompat.Type.ime()),
            hasTopBar = topBar != null,
            hasBottomBar = bottomBar?.isVisible == true
        )
        val total = Insets.add(rootPadding, padding.root)
        root.setPadding(total.left, total.top, total.right, total.bottom)
        topBar?.updatePadding(top = topBarPadding + padding.topBar)
        // The toolbars have a fixed height, which the padding would otherwise eat into.
        if (topBarHeight > 0) topBar?.updateLayoutParams { height = topBarHeight + padding.topBar }
        bottomBar?.updatePadding(bottom = bottomBarPadding + padding.bottomBar)
        // Consumed: BottomNavigationView would add the same inset a second time by itself.
        WindowInsetsCompat.CONSUMED
    }
}
