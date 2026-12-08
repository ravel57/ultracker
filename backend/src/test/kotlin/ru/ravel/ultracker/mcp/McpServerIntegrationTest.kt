package ru.ravel.ultracker.mcp

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import ru.ravel.ultracker.web.UiWorkspaceStore

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class McpServerIntegrationTest {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var store: UiWorkspaceStore
    @Autowired lateinit var jdbc: JdbcTemplate

    private lateinit var ownerId: String
    private lateinit var wsId: String
    private lateinit var projectId: String

    @BeforeEach
    fun setup() {
        store.clearAll()
        val owner = store.bootstrapFirstAdmin("Owner", "owner", "owner@example.com", "secret", "Main").data!!
        ownerId = owner.id
        wsId = store.workspaces.first().id
        val proj = store.createProjectFromTemplate(ownerId, wsId, "tpl-software", "Platform", "PLT", "", false).data!!
        projectId = proj.id
    }

    @Test
    fun `mcp enforces bearer auth, audience isolation, scopes, workflow rules, idempotency and revocation`() {
        // 1. Metadata endpoint is public
        mockMvc.perform(get("/.well-known/oauth-protected-resource"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.resource").value(store.mcpAudience))

        // 2. Unauthenticated MCP call returns 401 with WWW-Authenticate
        mockMvc.perform(
            post("/mcp")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}""")
        )
            .andExpect(status().isUnauthorized)
            .andExpect(header().exists(HttpHeaders.WWW_AUTHENTICATE))

        // 3. REST API token must be rejected by MCP (wrong aud)
        val restTok = store.issueToken(ownerId, wsId, "REST", "REST API", "admin", 30).data!!
        mockMvc.perform(
            post("/mcp")
                .header(HttpHeaders.AUTHORIZATION, "Bearer ${restTok.tokenValue}")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"jsonrpc":"2.0","id":2,"method":"initialize","params":{}}""")
        )
            .andExpect(status().isForbidden)

        // 4. Valid MCP token initializes session & lists 14 tools
        val mcpTok = store.issueToken(ownerId, wsId, "IDE MCP", "MCP", "scoped_workspace", 30).data!!
        val mcpSessionId = openSession(mcpTok.tokenValue)
        mockMvc.perform(
            post("/mcp")
                .header(HttpHeaders.AUTHORIZATION, "Bearer ${mcpTok.tokenValue}")
                .header("Mcp-Session-Id", mcpSessionId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"jsonrpc":"2.0","id":4,"method":"tools/list","params":{}}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.result.tools.length()").value(14))

        // 5. Create bug via MCP with idempotencyKey -> records source "MCP", replay returns same issue
        val createBody = """{
            "jsonrpc":"2.0",
            "id":5,
            "method":"tools/call",
            "params":{
                "name":"create_issue",
                "arguments":{
                    "projectKey":"PLT",
                    "title":"MCP created bug",
                    "typeId":"type-bug",
                    "idempotencyKey":"idem-001"
                }
            }
        }"""

        mockMvc.perform(
            post("/mcp")
                .header(HttpHeaders.AUTHORIZATION, "Bearer ${mcpTok.tokenValue}")
                .header("Mcp-Session-Id", mcpSessionId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(createBody)
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.result.isError").value(false))
            .andExpect(jsonPath("$.result.structuredContent.issue.key").value("PLT-1"))

        assertThat(store.issues).hasSize(1)
        assertThat(store.issues.first().history.first().source).isEqualTo("MCP")
        val createdIssueId = store.issues.first().id
        assertThat(jdbc.queryForMap("SELECT actor_id, integration_id, channel FROM integration_audit_events WHERE action = ? AND target_id = ?", "create_issue", createdIssueId))
            .containsEntry("actor_id", java.util.UUID.fromString(ownerId))
            .containsEntry("integration_id", mcpTok.id)
            .containsEntry("channel", "MCP")

        // The stored creation receipt survives reload and a new session.
        store.reloadFromDb()
        val replaySessionId = openSession(mcpTok.tokenValue)
        mockMvc.perform(
            post("/mcp")
                .header(HttpHeaders.AUTHORIZATION, "Bearer ${mcpTok.tokenValue}")
                .header("Mcp-Session-Id", replaySessionId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(createBody)
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.result.structuredContent.idempotentReplay").value(true))
        assertThat(store.issues).hasSize(1)

        // 6. Workflow transition without assigneeId returns isError=true + missingFields
        mockMvc.perform(
            post("/mcp")
                .header(HttpHeaders.AUTHORIZATION, "Bearer ${mcpTok.tokenValue}")
                .header("Mcp-Session-Id", mcpSessionId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{
                    "jsonrpc":"2.0",
                    "id":6,
                    "method":"tools/call",
                    "params":{
                        "name":"transition_issue",
                        "arguments":{"issueKey":"PLT-1","toStatusId":"st-in-progress"}
                    }
                }""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.result.isError").value(true))
            .andExpect(jsonPath("$.result.structuredContent.missingFields[0].id").value("assigneeId"))

        // 7. Read-only MCP token can search, but cannot create issues
        val roTok = store.issueToken(ownerId, wsId, "RO MCP", "MCP", "read_only", 30).data!!
        mockMvc.perform(delete("/mcp").header(HttpHeaders.AUTHORIZATION, "Bearer ${roTok.tokenValue}")
            .header("Mcp-Session-Id", mcpSessionId)).andExpect(status().isNotFound)
        val readSession = openSession(roTok.tokenValue)
        mockMvc.perform(
            post("/mcp")
                .header(HttpHeaders.AUTHORIZATION, "Bearer ${roTok.tokenValue}")
                .header("Mcp-Session-Id", readSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name":"search_issues","arguments":{"q":"MCP"}}}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.result.isError").value(false))
            .andExpect(jsonPath("$.result.structuredContent.total").value(1))

        mockMvc.perform(
            post("/mcp")
                .header(HttpHeaders.AUTHORIZATION, "Bearer ${roTok.tokenValue}")
                .header("Mcp-Session-Id", readSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"jsonrpc":"2.0","id":8,"method":"tools/call","params":{"name":"create_issue","arguments":{"projectKey":"PLT","title":"Denied"}}}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.result.isError").value(true))

        mockMvc.perform(delete("/mcp").header(HttpHeaders.AUTHORIZATION, "Bearer ${roTok.tokenValue}")
            .header("Mcp-Session-Id", readSession)).andExpect(status().isNoContent)
        mockMvc.perform(get("/mcp").header(HttpHeaders.AUTHORIZATION, "Bearer ${roTok.tokenValue}")
            .header("Mcp-Session-Id", readSession)).andExpect(status().isNotFound)

        // 8. Revoking MCP token immediately blocks further calls with 401
        check(store.revokeToken(ownerId, mcpTok.id).ok)
        mockMvc.perform(
            post("/mcp")
                .header(HttpHeaders.AUTHORIZATION, "Bearer ${mcpTok.tokenValue}")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"jsonrpc":"2.0","id":9,"method":"ping","params":{}}""")
        )
            .andExpect(status().isUnauthorized)
    }
    private fun openSession(token: String): String {
        fun postMcp(body: String) = post("/mcp").header(HttpHeaders.AUTHORIZATION, "Bearer $token")
            .contentType(MediaType.APPLICATION_JSON).content(body)
        val id = mockMvc.perform(postMcp("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26"}}"""))
            .andExpect(status().isOk).andExpect(jsonPath("$.result.protocolVersion").value("2025-03-26"))
            .andReturn().response.getHeader("Mcp-Session-Id")!!
        mockMvc.perform(postMcp("""{"jsonrpc":"2.0","method":"notifications/initialized"}""").header("Mcp-Session-Id", id))
            .andExpect(status().isAccepted)
        return id
    }

}
