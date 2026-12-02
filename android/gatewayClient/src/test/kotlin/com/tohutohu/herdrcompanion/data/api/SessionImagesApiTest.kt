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

class SessionImagesApiTest {
    private fun api(server: MockWebServer) = GatewayApi(OkHttpClient()) { Settings(server.url("/").toString(), "token") }

    private fun json(code: Int, body: String) = MockResponse.Builder().code(code).body(body).build()

    @Test
    fun セッションの画像を読み対応していないGatewayではnullを返す() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(json(200, """{"root":"/w","since":"x","more":true,"images":[{"path":"docs/a.png","name":"a.png","size":1,"width":2,"height":3,"contentType":"image/png","modifiedAt":"t","mentioned":true,"url":"/u","thumbnailUrl":"/t"}]}"""))
            server.enqueue(json(404, "404 page not found"))
            server.enqueue(json(500, """{"error":"broken"}"""))
            val images = api(server).sessionImages("claude:a", all = false)!!
            assertEquals("docs/a.png", images.images.single().path)
            assertEquals(true, images.more)
            val req = server.takeRequest()
            assertEquals("/v1/sessions/claude:a/images?scope=session", req.target)
            assertEquals("Bearer token", req.headers["Authorization"])
            assertNull(api(server).sessionImages("claude:a", all = true))
            assertEquals("/v1/sessions/claude:a/images?scope=all", server.takeRequest().target)
            assertFailsWith<GatewayException> { api(server).sessionImages("claude:a", all = true) }
        }
        Unit
    }
}
