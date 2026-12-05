package com.tohutohu.herdrcompanion.ui.input

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.NativeClipboard
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable

private val HTML = DataFlavor("text/html;class=java.lang.String")

@OptIn(ExperimentalComposeUiApi::class)
internal actual fun ClipEntry.readTextAndHtml(): Pair<String?, String?> {
    val transferable = nativeClipEntry as? Transferable ?: return null to null
    fun read(flavor: DataFlavor): String? =
        if (transferable.isDataFlavorSupported(flavor)) runCatching { transferable.getTransferData(flavor) as? String }.getOrNull() else null
    return read(DataFlavor.stringFlavor) to read(HTML)
}

internal actual fun listPasteClipboard(base: Clipboard): Clipboard = object : Clipboard {
    override suspend fun getClipEntry(): ClipEntry? = listPasteEntry(base)
    override suspend fun setClipEntry(clipEntry: ClipEntry?) = base.setClipEntry(clipEntry)
    override val nativeClipboard: NativeClipboard get() = base.nativeClipboard
}
