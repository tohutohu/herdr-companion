package com.tohutohu.herdrcompanion.desktop

import com.tohutohu.herdrcompanion.data.api.GatewayApi
import com.tohutohu.herdrcompanion.data.api.InteractionResponseDto
import com.tohutohu.herdrcompanion.data.api.MessageDto
import com.tohutohu.herdrcompanion.data.api.SessionDto

/** Desktop's uncached repository; the Gateway/provider remains the source of truth. */
class DesktopGatewayRepository(private val api: GatewayApi) {
    suspend fun sessions(): List<SessionDto> = api.sessions()

    suspend fun session(id: String): SessionDto = api.session(id)

    suspend fun archivedSessions(offset: Int, limit: Int) = api.archivedSessions(offset, limit)

    /** Null when the gateway cannot search. */
    suspend fun searchArchivedSessions(query: String): List<SessionDto>? =
        api.searchArchivedSessions(query)?.sessions

    suspend fun messages(id: String, after: String? = null): List<MessageDto> =
        api.messages(id, after).messages

    suspend fun messageSnapshot(id: String, after: String? = null) = api.messages(id, after)

    /** Null when nothing changed since the last snapshot for the same request. */
    suspend fun changedMessageSnapshot(id: String, after: String) = api.messagesIfChanged(id, after)

    suspend fun send(id: String, text: String, uploads: List<String> = emptyList()) =
        api.sendMessage(id, text, uploads)

    suspend fun respond(id: String, response: InteractionResponseDto) = api.respond(id, response)

    suspend fun setMode(id: String, mode: String) = api.setMode(id, mode)

    /** The session with the change pending, until the agent uses it. */
    suspend fun setModel(id: String, model: String): SessionDto = api.setModel(id, model)

    suspend fun setEffort(id: String, effort: String): SessionDto = api.setEffort(id, effort)

    suspend fun setNotify(id: String, level: String?): SessionDto = api.setSessionNotify(id, level)

    suspend fun interrupt(id: String) = api.interrupt(id)

    suspend fun models(provider: String) = api.models(provider)

    /** The whole conversation read past the gateway's caches, with what it found missed. */
    suspend fun reload(id: String, shown: List<String>) = api.reload(id, shown)

    suspend fun markSeen(id: String) = api.markSeen(id)
}
