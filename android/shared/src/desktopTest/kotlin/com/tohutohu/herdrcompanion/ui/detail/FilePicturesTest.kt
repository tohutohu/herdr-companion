package com.tohutohu.herdrcompanion.ui.detail

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.tohutohu.herdrcompanion.data.Message
import com.tohutohu.herdrcompanion.data.api.BlockDto
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FilePicturesTest {
    @get:Rule val rule = createComposeRule()

    @get:Rule val dir = TemporaryFolder()

    @Test
    fun 報告が挙げた画像は本文の下に並びタップでそのファイルを開く() {
        val picture = dir.newFile("a.png")
        ImageIO.write(BufferedImage(30, 60, BufferedImage.TYPE_INT_RGB), "png", picture)
        var opened: String? = null
        val asked = mutableListOf<String>()
        rule.setContent {
            MaterialTheme {
                MessageItem(
                    message = Message(
                        "m", "assistant", 0,
                        listOf(
                            BlockDto("text", text = "撮りました。"),
                            BlockDto("file", path = "docs/screenshots/a.png", url = "/v1/x/images/content?path=a&v=1"),
                            BlockDto("file", path = "main.go"),
                            // Named, but the gateway found no picture there.
                            BlockDto("file", path = "gone.png"),
                        ),
                    ),
                    resolveUrl = { asked += it; picture.absolutePath }, formatFileSize = { "$it" },
                    onOpenFile = { path, _ -> opened = path }, onOpenImage = {},
                    interactionsEnabled = true, onRespond = {},
                )
            }
        }
        rule.onNodeWithText("main.go").assertExists()
        rule.onAllNodesWithContentDescription("gone.png").fetchSemanticsNodes().let { assertEquals(0, it.size) }
        rule.waitUntil(10_000) {
            rule.onNodeWithContentDescription("docs/screenshots/a.png").fetchSemanticsNode().size.width > 0
        }
        rule.onNodeWithContentDescription("docs/screenshots/a.png").performClick()
        rule.runOnIdle {
            assertEquals("docs/screenshots/a.png", opened)
            assertEquals(setOf("/v1/x/images/content?path=a&v=1&max=960"), asked.toSet())
        }
    }
}
