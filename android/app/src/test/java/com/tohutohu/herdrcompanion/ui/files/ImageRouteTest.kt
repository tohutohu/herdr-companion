package com.tohutohu.herdrcompanion.ui.files

import com.tohutohu.herdrcompanion.ui.ImageRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageRouteTest {
    @Test
    fun `一覧から開いた画像は前後の画像だけを持つ`() {
        val urls = List(200) { "http://gw/$it" }
        val route = ImageRoute.among(urls[100], urls)
        assertEquals(61, route.all.size)
        assertEquals(urls[70], route.all.first())
        assertEquals(urls.take(31), ImageRoute.among(urls[0], urls).all)
        assertTrue(ImageRoute.among("http://gw/other", urls).all.isEmpty())
    }

    @Test
    fun `画像のURLからファイル名を取り出す`() {
        assertEquals("新 画面.png", workspaceImageName("http://gw/v1/sessions/claude:a/images/content?path=docs%2F%E6%96%B0+%E7%94%BB%E9%9D%A2.png&v=1"))
        assertEquals("", workspaceImageName("http://gw/v1/sessions/claude:a/messages/m/images/0"))
    }
}
