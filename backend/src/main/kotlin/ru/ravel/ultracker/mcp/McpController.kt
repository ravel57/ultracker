package ru.ravel.ultracker.mcp

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*
import ru.ravel.ultracker.web.UiWorkspaceStore
import tools.jackson.databind.ObjectMapper
import java.net.URI
import java.security.MessageDigest
import java.util.HexFormat

private const val SESSION_HEADER = "Mcp-Session-Id"
private const val VERSION_HEADER = "MCP-Protocol-Version"
private const val DEFAULT_VERSION = "2025-06-18"
private val SUPPORTED_VERSIONS = setOf(DEFAULT_VERSION, "2025-03-26")

@Tag(name = "MCP Server", description = "Model Context Protocol (Streamable HTTP, JSON-RPC 2.0) с Bearer JWT авторизацией")
@RestController
class McpController(
    private val tokenVerifier: McpTokenVerifier,
    private val toolExecutor: McpToolExecutor,
    private val store: UiWorkspaceStore,
    private val sessions: McpSessions,
    private val oidc: McpOidcTokens,
    private val objectMapper: ObjectMapper,
    @Value("\${ultracker.mcp.public-url:}") private val publicUrl: String
) {
    private val nonReplayableWrites = setOf("update_issue", "transition_issue", "delete_issue", "add_comment", "create_issue_link", "delete_issue_link")

    @Operation(summary = "OAuth Protected Resource Metadata для MCP-клиентов")
    @GetMapping("/.well-known/oauth-protected-resource", "/.well-known/oauth-protected-resource/mcp")
    fun protectedResourceMetadata(request: HttpServletRequest): Map<String, Any> = buildMap {
        put("resource", store.mcpAudience)
        put("mcp_endpoint", endpoint(request))
        if (oidc.issuer.isNotBlank()) put("authorization_servers", listOf(oidc.issuer))
        put("bearer_methods_supported", listOf("header"))
        put("scopes_supported", MCP_OPERATIONS)
    }

    @Operation(summary = "MCP Streamable HTTP JSON-RPC 2.0 endpoint")
    @PostMapping(
        value = ["/mcp", "/mcp/streamable-http"],
        consumes = [MediaType.APPLICATION_JSON_VALUE],
        produces = [MediaType.APPLICATION_JSON_VALUE, MediaType.TEXT_EVENT_STREAM_VALUE]
    )
    fun handleMcpPost(
        @RequestHeader(HttpHeaders.AUTHORIZATION, required = false) authorization: String?,
        @RequestHeader(SESSION_HEADER, required = false) sessionId: String?,
        @RequestHeader(VERSION_HEADER, required = false) protocol: String?,
        @RequestHeader(HttpHeaders.ACCEPT, required = false) accept: String?,
        @RequestBody body: Any,
        request: HttpServletRequest
    ): ResponseEntity<Any> {
        val message = body as? Map<*, *>
        return try {
            val ctx = tokenVerifier.authenticate(authorization)
            if (message?.get("method") == "initialize") {
                if (message["jsonrpc"] != "2.0" || !validId(message["id"]) || sessionId != null) {
                    throw McpAuthException(400, "Недопустимый запрос initialize.")
                }
                val requested = (message["params"] as? Map<*, *>)?.get("protocolVersion")
                val version = SUPPORTED_VERSIONS.find { it == requested } ?: DEFAULT_VERSION
                val session = sessions.open(ctx, version)
                val result = mapOf(
                    "protocolVersion" to version,
                    "capabilities" to mapOf("tools" to mapOf("listChanged" to false), "resources" to mapOf("listChanged" to false)),
                    "serverInfo" to mapOf("name" to "ultracker-mcp", "version" to "1.1.0")
                )
                return send(result(message["id"], result), accept, session.id)
            }

            val sessionMethod = message?.get("method")?.toString().orEmpty()
            if (sessionMethod == "notifications/initialized" && (message?.get("jsonrpc") != "2.0" || message.containsKey("id"))) {
                throw McpAuthException(400, "Недопустимое уведомление notifications/initialized.")
            }
            val session = sessions.require(sessionId, ctx, protocol, sessionMethod)
            if (message != null) {
                val reply = dispatch(ctx, session, message)
                if (reply == null) ResponseEntity.accepted().build() else send(reply, accept)
            } else if (body is List<*> && body.isNotEmpty() && body.size <= 50 && session.protocolVersion == "2025-03-26") {
                val replies = body.mapNotNull { item ->
                    (item as? Map<*, *>)?.let { dispatch(ctx, session, it) } ?: if (item !is Map<*, *>) error(null, -32600, "Invalid Request") else null
                }
                if (replies.isEmpty()) ResponseEntity.accepted().build() else send(replies, accept)
            } else throw McpAuthException(400, "Недопустимое сообщение JSON-RPC.")
        } catch (ex: McpAuthException) {
            failure(request, ex, message?.get("id"))
        }
    }

    private fun dispatch(ctx: McpAuthContext, session: McpSession, message: Map<*, *>): Map<String, Any?>? {
        val id = message["id"]
        val method = message["method"] as? String
        if (message["jsonrpc"] != "2.0" || (id != null && !validId(id))) {
            return error(null, -32600, "Invalid Request")
        }
        if (id == null && (method?.startsWith("notifications/") == true || message.containsKey("result") || message.containsKey("error"))) {
            return null
        }
        if (method == null || id == null) return error(id, -32600, "Invalid Request")
        val params = message["params"] as? Map<*, *> ?: emptyMap<String, Any>()
        return when (method) {
            "ping" -> result(id, emptyMap<String, Any>())
            "tools/list" -> result(id, mapOf("tools" to toolExecutor.toolDefinitions()))
            "tools/call" -> {
                val name = params["name"] as? String ?: return error(id, -32602, "Missing tool name")
                @Suppress("UNCHECKED_CAST")
                val args = params["arguments"] as? Map<String, Any?> ?: emptyMap()
                val requestId = objectMapper.writeValueAsString(id)
                if (name in nonReplayableWrites && !session.claimWrite(requestId)) {
                    return error(id, -32600, "Этот идентификатор уже использован для изменения или достигнут лимит запросов сессии.")
                }
                val fallback = if (name == "create_issue") {
                    val hash = MessageDigest.getInstance("SHA-256").digest("${session.id}/$requestId".toByteArray())
                    "rpc-" + HexFormat.of().formatHex(hash)
                } else null
                val outcome = toolExecutor.executeTool(ctx, name, args, fallback)
                result(id, mapOf(
                    "content" to listOf(mapOf("type" to "text", "text" to objectMapper.writeValueAsString(outcome.payload))),
                    "structuredContent" to outcome.payload,
                    "isError" to outcome.isError
                ))
            }
            "resources/list" -> result(id, mapOf("resources" to toolExecutor.listResources(ctx)))
            "resources/read" -> {
                val uri = params["uri"] as? String ?: return error(id, -32602, "Missing resource URI")
                val outcome = toolExecutor.readResource(ctx, uri)
                if (outcome.isError) error(id, -32602, "Ресурс недоступен.")
                else result(id, mapOf("contents" to listOf(mapOf(
                    "uri" to uri, "mimeType" to "application/json", "text" to objectMapper.writeValueAsString(outcome.payload)
                ))))
            }
            else -> error(id, -32601, "Method not found")
        }
    }

    @GetMapping("/mcp", "/mcp/streamable-http")
    fun handleMcpGet(
        @RequestHeader(HttpHeaders.AUTHORIZATION, required = false) authorization: String?,
        @RequestHeader(SESSION_HEADER, required = false) sessionId: String?,
        @RequestHeader(VERSION_HEADER, required = false) protocol: String?,
        request: HttpServletRequest
    ): ResponseEntity<Any> = try {
        sessions.require(sessionId, tokenVerifier.authenticate(authorization), protocol, "GET")
        ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).header(HttpHeaders.ALLOW, "POST, DELETE").build()
    } catch (ex: McpAuthException) {
        failure(request, ex)
    }

    @DeleteMapping("/mcp", "/mcp/streamable-http")
    fun handleMcpDelete(
        @RequestHeader(HttpHeaders.AUTHORIZATION, required = false) authorization: String?,
        @RequestHeader(SESSION_HEADER, required = false) sessionId: String?,
        @RequestHeader(VERSION_HEADER, required = false) protocol: String?,
        request: HttpServletRequest
    ): ResponseEntity<Any> = try {
        sessions.close(sessionId, tokenVerifier.authenticate(authorization), protocol)
        ResponseEntity.noContent().build()
    } catch (ex: McpAuthException) {
        failure(request, ex)
    }

    private fun endpoint(request: HttpServletRequest): String = publicUrl.ifBlank {
        val requestUrl = URI.create(request.requestURL.toString())
        requestUrl.resolve("/mcp").toString()
    }

    private fun failure(request: HttpServletRequest, ex: McpAuthException, id: Any? = null): ResponseEntity<Any> {
        val response = ResponseEntity.status(ex.statusCode).contentType(MediaType.APPLICATION_JSON)
        if (ex.statusCode == 401) {
            val uri = URI.create(endpoint(request))
            val metadata = uri.resolve("/.well-known/oauth-protected-resource" + uri.path)
            response.header(HttpHeaders.WWW_AUTHENTICATE, """Bearer realm="ultracker-mcp", resource_metadata="$metadata"""")
        }
        return response.body(error(id, -32001, ex.message ?: "Не удалось выполнить запрос MCP."))
    }

    private fun send(payload: Any, accept: String?, sessionId: String? = null): ResponseEntity<Any> {
        val response = ResponseEntity.ok()
        if (sessionId != null) response.header(SESSION_HEADER, sessionId)
        if (accept?.contains("text/event-stream", ignoreCase = true) == true && !accept.contains("application/json", ignoreCase = true)) {
            return response.contentType(MediaType.TEXT_EVENT_STREAM).body("event: message\ndata: ${objectMapper.writeValueAsString(payload)}\n\n")
        }
        return response.contentType(MediaType.APPLICATION_JSON).body(payload)
    }

    private fun validId(id: Any?): Boolean = id is String || id is Number
    private fun result(id: Any?, body: Any) = mapOf("jsonrpc" to "2.0", "id" to id, "result" to body)
    private fun error(id: Any?, code: Int, message: String) = mapOf("jsonrpc" to "2.0", "id" to id, "error" to mapOf("code" to code, "message" to message))
}
