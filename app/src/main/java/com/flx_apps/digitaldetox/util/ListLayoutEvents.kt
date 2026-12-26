package com.flx_apps.digitaldetox.util

import android.os.Build
import android.view.accessibility.AccessibilityEvent

/**
 * Tells the scroll events a list sends for being laid out anew from the ones for a scroll. A
 * RecyclerView sends one with no distance in either direction whenever other items come to be on
 * screen without anybody scrolling: a message that comes in, the keyboard opening, the text field
 * below a chat growing by a line. Taken for a scroll of unknown length, a few minutes of writing
 * in a chat look like doomscrolling.
 *
 * RecyclerView before 1.1 reports no distance for real scrolls either, under the same class name.
 * So an app's events only count as layout once it has reported a distance for one of its lists.
 */
class ListLayoutEvents {
    private val appsReportingDistances = HashSet<String>()

    /** Whether [event] only says that a list was laid out anew. */
    fun isLayoutOnly(event: AccessibilityEvent): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        if (event.className?.toString() != RECYCLER_VIEW) return false
        val app = event.packageName?.toString() ?: return false
        if (event.scrollDeltaX != 0 || event.scrollDeltaY != 0) {
            appsReportingDistances += app
            return false
        }
        return app in appsReportingDistances
    }

    private companion object {
        const val RECYCLER_VIEW = "androidx.recyclerview.widget.RecyclerView"
    }
}
