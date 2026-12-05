package com.tohutohu.herdrcompanion.ui.input

import android.content.ClipboardManager
import androidx.compose.ui.platform.AndroidClipboard
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard

internal actual fun ClipEntry.readTextAndHtml(): Pair<String?, String?> {
    val item = clipData.takeIf { it.itemCount > 0 }?.getItemAt(0) ?: return null to null
    return item.text?.toString() to item.htmlText
}

internal actual fun listPasteClipboard(base: Clipboard): Clipboard = object : AndroidClipboard {
    override suspend fun getClipEntry(): ClipEntry? = listPasteEntry(base)
    override suspend fun setClipEntry(clipEntry: ClipEntry?) = base.setClipEntry(clipEntry)
    override val clipboardManager: ClipboardManager get() = base.nativeClipboard
}
