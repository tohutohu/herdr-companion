package com.tohutohu.herdrcompanion.data.api

import com.tohutohu.herdrcompanion.data.Settings
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import kotlin.test.Test

class MentionedFilesApiTest {
    private fun api(server: MockWebServer) = GatewayApi(OkHttpClient()) { Settings(server.url("/").toString(), "token") }

    private fun json(code: Int, body: String) = MockResponse.Builder().code(code).body(body).build()

    @Test
    fun 会話に出たファイルを読み対応していないGatewayではnullを返す() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(json(200, """{"files":[{"path":"docs/a.png","name":"a.png","size":1,"contentType":"image/png","source":"reply","messageId":"m","mentionedAt":"t","downloadUrl":"/d","thumbnailUrl":"/t"},{"path":"gone.md","name":"gone.md","size":0,"source":"tool","messageId":"m","mentionedAt":"t","missing":true}]}"""))
            server.enqueue(json(404, "404 page not found"))
            server.enqueue(json(500, """{"error":"broken"}"""))
            val files = api(server).mentionedFiles("claude:a", tools = false)!!
            assertEquals(listOf("docs/a.png" to "/t", "gone.md" to null), files.map { it.path to it.thumbnailUrl })
            assertEquals(listOf(false, true), files.map { it.missing })
            val req = server.takeRequest()
            assertEquals("/v1/sessions/claude:a/files/mentioned", req.target)
            assertEquals("Bearer token", req.headers["Authorization"])
            assertNull(api(server).mentionedFiles("claude:a", tools = true))
            assertEquals("/v1/sessions/claude:a/files/mentioned?tools=1", server.takeRequest().target)
            assertFailsWith<GatewayException> { api(server).mentionedFiles("claude:a", tools = true) }
        }
        Unit
    }
}
