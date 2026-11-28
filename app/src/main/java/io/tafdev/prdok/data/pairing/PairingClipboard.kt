package io.tafdev.prdok.data.pairing

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build

/** Text read from the clipboard, with the moment it was copied so it can be told apart later. */
class ClipboardText(val text: String, val copiedAt: Long) {
    // The text may be a pairing key, which must never end up in a log.
    override fun toString() = "ClipboardText(<redacted>)"
}

/**
 * The clipboard, as far as pairing needs it. Read only when the user taps a button that asks
 * for it, never on its own. An interface so the logic on top of it can be unit-tested.
 */
interface PairingClipboard {
    /** The plain text on the clipboard, or null when it holds none. */
    fun read(): ClipboardText?

    /** Removes a used pairing key, unless something else has been copied since it was [read]. */
    fun clearIfUnchanged(read: ClipboardText)
}

/**
 * Reads must follow a tap: Android 10+ hands the clipboard only to the app with window focus,
 * which a tapped button always has. Android 12+ shows its "pasted" toast on each read, which is
 * expected right after the user asks to paste.
 */
class SystemPairingClipboard(context: Context) : PairingClipboard {

    private val clipboard = context.applicationContext.getSystemService(ClipboardManager::class.java)

    override fun read(): ClipboardText? {
        // The description can be checked without the toast, so a clipboard without text is never read.
        val description = clipboard.primaryClipDescription ?: return null
        if (!description.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN)) return null
        val text = clipboard.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.text?.toString()
            ?: return null
        return ClipboardText(text, description.timestamp)
    }

    override fun clearIfUnchanged(read: ClipboardText) {
        if (clipboard.primaryClipDescription?.timestamp != read.copiedAt) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            clipboard.clearPrimaryClip()
        } else {
            clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
        }
    }
}
