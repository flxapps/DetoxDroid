package com.flx_apps.digitaldetox.util

import android.content.Context
import android.widget.Toast
import androidx.compose.ui.platform.UriHandler
import com.flx_apps.digitaldetox.R

/**
 * Opens [uri], or shows the address when no app on the phone takes it, like a mail address on a
 * phone without a mail app.
 */
fun UriHandler.openUriOrShow(context: Context, uri: String) {
    runCatching { openUri(uri) }.onFailure {
        val address = uri.removePrefix("mailto:")
        Toast.makeText(
            context, context.getString(R.string.about_link_noApp, address), Toast.LENGTH_LONG
        ).show()
    }
}
