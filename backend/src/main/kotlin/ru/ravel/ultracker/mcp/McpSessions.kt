package ru.ravel.ultracker.mcp

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant
import java.util.UUID

data class McpSession(
    val id: String,
    val actorId: String,
    val integrationId: String,
    val protocolVersion: String,
    var expiresAt: Instant,
    var initialized: Boolean = false
) {
    private val usedWrites = mutableSetOf<String>()

    @Synchronized
    fun claimWrite(id: String): Boolean = usedWrites.size < 4096 && usedWrites.add(id)
}

@Component
class McpSessions(@Value("\${ultracker.mcp.session-ttl:PT30M}") private val ttl: Duration) {
    private val sessions = mutableMapOf<String, McpSession>()

    init { require(!ttl.isNegative && !ttl.isZero) }

    @Synchronized
    fun open(ctx: McpAuthContext, version: String): McpSession {
        val now = Instant.now()
        sessions.values.removeIf { !it.expiresAt.isAfter(now) }
        if (sessions.size >= 4096) throw McpAuthException(503, "Достигнут лимит MCP-сессий.")
        val session = McpSession(UUID.randomUUID().toString(), ctx.actorId, ctx.tokenId, version, now.plus(ttl))
        sessions[session.id] = session
        return session
    }

    @Synchronized
    fun require(id: String?, ctx: McpAuthContext, protocol: String?, method: String): McpSession {
        if (id.isNullOrBlank()) throw McpAuthException(400, "Требуется заголовок Mcp-Session-Id.")
        val session = sessions[id] ?: throw McpAuthException(404, "MCP-сессия не найдена. Выполните initialize.")
        val now = Instant.now()
        if (!session.expiresAt.isAfter(now)) {
            sessions.remove(id)
            throw McpAuthException(404, "Срок MCP-сессии истёк. Выполните initialize.")
        }
        if (session.actorId != ctx.actorId || session.integrationId != ctx.tokenId) {
            throw McpAuthException(404, "MCP-сессия не найдена. Выполните initialize.")
        }
        if (protocol != null && protocol != session.protocolVersion) {
            throw McpAuthException(400, "Версия протокола не совпадает с версией MCP-сессии.")
        }
        if (method == "notifications/initialized") session.initialized = true
        if (!session.initialized && method !in setOf("GET", "DELETE")) {
            throw McpAuthException(400, "Отправьте notifications/initialized перед вызовом инструмента.")
        }
        session.expiresAt = now.plus(ttl)
        return session
    }

    @Synchronized
    fun close(id: String?, ctx: McpAuthContext, protocol: String?) {
        sessions.remove(require(id, ctx, protocol, "DELETE").id)
    }
}
