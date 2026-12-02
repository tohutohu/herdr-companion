package com.tohutohu.herdrcompanion.ui.images

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.tohutohu.herdrcompanion.data.api.SessionImageDto
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test

class SessionImagesScreenTest {
    @get:Rule val rule = createComposeRule()

    private val home = SessionImageDto("docs/screenshots/home.png", "home.png", modifiedAt = "t1", url = "/home", thumbnailUrl = "/home&max=480")
    private var state by mutableStateOf(SessionImagesUiState())
    private val events = mutableListOf<Any>()

    private fun show(initial: SessionImagesUiState) {
        state = initial
        rule.setContent {
            MaterialTheme {
                SessionImagesScreen(
                    state = state, resolveUrl = { it }, formatTime = { "at $it" },
                    onBack = { events += "back" }, onShowAll = { events += it }, onRefresh = { events += "refresh" }, onOpen = { events += it },
                )
            }
        }
    }

    @Test
    fun 画像の名前と場所を並べタップした画像を開く() {
        show(SessionImagesUiState(images = listOf(home)))
        rule.onNodeWithText("at t1 · docs/screenshots").assertExists()
        rule.onNodeWithContentDescription("home.png", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("home.png").performClick()
        rule.onNodeWithText("All in folder").performClick()
        rule.runOnIdle { assertEquals(listOf<Any>(home, true), events) }
    }

    @Test
    fun 画像がないときと読めないときはその理由を出す() {
        show(SessionImagesUiState(images = emptyList()))
        rule.onNodeWithText("No images since this session began.").assertExists()
        rule.runOnIdle { state = SessionImagesUiState(images = null, error = "This Gateway cannot list images yet.") }
        rule.onNodeWithText("This Gateway cannot list images yet.").assertExists()
        rule.onNodeWithText("Retry").performClick()
        rule.runOnIdle { assertEquals(listOf<Any>("refresh"), events) }
    }
}
