package ru.ravel.ultasker.web

import jakarta.servlet.http.Cookie
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import tools.jackson.databind.ObjectMapper

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SpaAndUiApiIntegrationTest {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var applicationContext: org.springframework.context.ApplicationContext
    @Autowired lateinit var store: UiWorkspaceStore
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    lateinit var mappings: RequestMappingHandlerMapping

    @BeforeEach
    fun cleanStore() {
        store.clearAll()
    }

    @Test
    fun `issue replies notify the original author once and require current project access`() {
        setupOwner()
        val ownerId = store.users.single().id
        val workspaceId = store.workspaces.single().id
        val member = requireNotNull(
            store.createUserAccount(ownerId, workspaceId, "Member", "member", "member@example.invalid", "", "memberpass", "member").data
        )
        val project = requireNotNull(
            store.createProjectFromTemplate(ownerId, workspaceId, "tpl-software", "Private replies", "RPL", "", true).data
        )
        check(store.setUserProjectAccess(ownerId, project.id, member.id, "member").ok)
        val first = requireNotNull(store.createIssue(ownerId, "UI", project.id, "First", typeId = "type-task").data)
        val second = requireNotNull(store.createIssue(ownerId, "UI", project.id, "Second", typeId = "type-task").data)
        check(store.addComment(member.id, first.id, "Original").ok)
        val original = first.comments.single()

        assertThat(store.addComment(ownerId, second.id, "Wrong issue", original.id).ok).isFalse()
        assertThat(second.comments).isEmpty()
        assertThat(store.addComment(ownerId, first.id, "Reply to @member.", original.id).ok).isTrue()
        assertThat(first.comments.last().replyToId).isEqualTo(original.id)
        assertThat(store.notifications.filter { it.recipientId == member.id }.map { it.type }).containsExactly("reply")

        check(store.setUserProjectAccess(ownerId, project.id, member.id, "").ok)
        assertThat(store.addComment(ownerId, first.id, "Follow-up", original.id).ok).isTrue()
        assertThat(store.notifications.count { it.recipientId == member.id }).isEqualTo(1)
    }

    @Test
    fun `default OpenAPI includes every web controller operation with its session contract`() {
        mockMvc.perform(get("/v3/api-docs/swagger-config"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$['urls.primaryName']").value("all"))

        val content = mockMvc.perform(get("/v3/api-docs/all"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.paths['/api/auth/login'].post.security").doesNotExist())
            .andExpect(jsonPath("$.paths['/api/ui/state'].get.security[0].sessionCookie").isArray)
            .andExpect(jsonPath("$.paths['/api/ui/issues'].get.security[0].sessionCookie").isArray)
            .andExpect(jsonPath("$.paths['/api/ui/projects/{projectId}/statuses'].get.responses['404']").exists())
            .andExpect(jsonPath("$.paths['/api/v1/issues'].get.security[0].bearerAuth").isArray)
            .andExpect(jsonPath("$.paths['/api/v1/me'].get.responses['401']").exists())
            .andExpect(jsonPath("$.components.schemas.UiStateResponse.properties.issues.items['\$ref']").value("#/components/schemas/UiIssue"))
            .andExpect(jsonPath("$.paths['/api/ui/issues/{issueId}/comments'].post.requestBody.content['application/json'].schema['\$ref']").value("#/components/schemas/UiCommentRequest"))
            .andExpect(jsonPath("$.components.schemas.UiIssueActionResponse.properties.data.oneOf[0]['\$ref']").value("#/components/schemas/UiIssue"))
            .andReturn().response.contentAsString
        val paths = objectMapper.readTree(content).path("paths")
        val webControllers = setOf(AppAuthController::class.java, AppUiApiController::class.java, AppUiReadController::class.java)
        mappings.handlerMethods.filterValues { it.beanType in webControllers }.keys.forEach { mapping ->
            mapping.patternValues.forEach { path ->
                mapping.methodsCondition.methods.forEach { method ->
                    val operation = paths.path(path).path(method.name.lowercase())
                    assertThat(operation.path("summary").asString()).describedAs("$method $path").isNotBlank()
                    assertThat(operation.path("responses").path("200").path("content").has("application/json"))
                        .describedAs("$method $path response schema").isTrue()
                }
            }
        }
    }

    @Test
    fun `web reads use session permissions for search, private projects and tokens`() {
        val ownerSession = setupOwner()
        val ownerId = store.users.single().id
        val workspaceId = store.workspaces.single().id
        val reader = requireNotNull(store.createUserAccount(ownerId, workspaceId, "Reader", "reader", "reader@example.com", "", "readerpass", "member").data)
        val readerSession = loginAs("reader", "readerpass")
        val publicProject = requireNotNull(
            store.createProjectFromTemplate(ownerId, workspaceId, "tpl-software", "Visible", "VIS", "", false).data
        )
        val privateProject = requireNotNull(
            store.createProjectFromTemplate(ownerId, workspaceId, "tpl-software", "Private", "PRV", "", true).data
        )
        val visibleIssue = requireNotNull(
            store.createIssue(ownerId, "UI", publicProject.id, "Public task", typeId = "type-task", tags = listOf("release")).data
        )
        val privateIssue = requireNotNull(
            store.createIssue(ownerId, "UI", privateProject.id, "Private task", typeId = "type-task", tags = listOf("release")).data
        )
        val link = requireNotNull(store.createLink(ownerId, "UI", visibleIssue.id, privateIssue.id, publicProject.linkTypes.first().id).data)
        check(store.issueToken(ownerId, workspaceId, "Owner integration", "REST API", "read_only", 7).ok)
        val otherWorkspace = requireNotNull(store.createWorkspace(ownerId, "Other workspace").data)
        val outsider = requireNotNull(store.createUserAccount(ownerId, otherWorkspace.id, "Outsider", "outsider", "out@example.com", "", "outsiderpass", "member").data)
        val canvas = UiCanvas("isolation-canvas", publicProject.id, "Ideas", mutableListOf(
            UiCanvasNode("restricted-task", "sticky", 0, 0, text = "Private note", linkedIssueId = privateIssue.id),
            UiCanvasNode("public-task", "task", 100, 0, issueId = visibleIssue.id)
        ), mutableListOf(UiCanvasEdge("restricted-edge", "public-task", "restricted-task", "Private edge", link.id)))
        store.canvases += canvas
        check(store.setUserProjectAccess(ownerId, privateProject.id, reader.id, "member").ok)
        check(store.addComment(ownerId, privateIssue.id, "@reader Private discussion").ok)
        mockMvc.perform(get("/api/ui/canvases/${canvas.id}").cookie(*readerSession))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.nodes[0].linkedIssueId").value(privateIssue.id))
        check(store.setUserProjectAccess(ownerId, privateProject.id, reader.id, "").ok)

        mockMvc.perform(get("/api/ui/boards"))
            .andExpect(status().isUnauthorized)
        mockMvc.perform(get("/api/ui/workspaces/$workspaceId/projects").cookie(*readerSession))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].id").value(publicProject.id))
        mockMvc.perform(get("/api/ui/issues").param("q", "RELEASE").param("statusId", "st-todo").cookie(*readerSession))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.totalElements").value(1))
            .andExpect(jsonPath("$.items[0].id").value(visibleIssue.id))
        mockMvc.perform(get("/api/ui/issues/${privateIssue.id}").cookie(*readerSession))
            .andExpect(status().isNotFound)
        mockMvc.perform(get("/api/ui/issues/${visibleIssue.id}/links").cookie(*readerSession))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(0))
        mockMvc.perform(delete("/api/ui/links/${link.id}").cookie(*readerSession))
            .andExpect(status().isBadRequest)
        assertThat(store.links.map { it.id }).contains(link.id)
        mockMvc.perform(get("/api/ui/issues/${visibleIssue.id}/history").cookie(*readerSession))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$[?(@.field == 'link')]").isEmpty)
        mockMvc.perform(get("/api/ui/state").cookie(*readerSession))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.allProjects.length()").value(1))
            .andExpect(jsonPath("$.allProjects[0].id").value(publicProject.id))
            .andExpect(jsonPath("$.issues.length()").value(1))
            .andExpect(jsonPath("$.issues[0].id").value(visibleIssue.id))
            .andExpect(jsonPath("$.issues[0].history[?(@.field == 'link')]").isEmpty)
            .andExpect(jsonPath("$.allWorkspaces.length()").value(1))
            .andExpect(jsonPath("$.users[?(@.id == '${outsider.id}')]").isEmpty)
            .andExpect(jsonPath("$.canvases[0].nodes[0].kind").value("restricted"))
            .andExpect(jsonPath("$.canvases[0].nodes[0].text").doesNotExist())
            .andExpect(jsonPath("$.canvases[0].nodes[0].linkedIssueId").doesNotExist())
            .andExpect(jsonPath("$.canvases[0].edges[0].label").isEmpty)
            .andExpect(jsonPath("$.canvases[0].edges[0].linkedTrackerLinkId").doesNotExist())
            .andExpect(jsonPath("$.notifications[0].accessible").value(false))
            .andExpect(jsonPath("$.notifications[0].issueKey").doesNotExist())
            .andExpect(jsonPath("$.notifications[0].issueId").doesNotExist())
            .andExpect(jsonPath("$.notifications[0].actorName").doesNotExist())
        mockMvc.perform(post("/api/ui/canvases/${canvas.id}/nodes/restricted-task/convert-to-issue")
            .cookie(*readerSession).contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isNotFound)
        mockMvc.perform(get("/api/ui/boards").param("projectId", privateProject.id).cookie(*readerSession))
            .andExpect(status().isNotFound)
        mockMvc.perform(get("/api/ui/accounts").param("workspaceId", workspaceId).cookie(*readerSession))
            .andExpect(status().isForbidden)
        mockMvc.perform(get("/api/ui/workspaces/$workspaceId/tokens").cookie(*readerSession))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$[0].tokenValue").value(""))
        mockMvc.perform(get("/api/ui/workspaces/$workspaceId/tokens").cookie(*ownerSession))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$[0].tokenValue").isNotEmpty)
    }

    @Test
    fun `drag reorder saves a relative position in the full column`() {
        val session = setupOwner()
        val ownerId = store.users.single().id
        val workspaceId = store.workspaces.single().id
        val project = requireNotNull(
            store.createProjectFromTemplate(ownerId, workspaceId, "tpl-software", "Board", "BOARD", "", false).data
        )
        val board = store.projectBoards(project.id).single()
        val column = board.columns.first { it.value == "st-todo" }
        val issues = listOf("First", "Filtered out", "Third").map { title ->
            requireNotNull(store.createIssue(ownerId, "UI", project.id, title, typeId = "type-task").data)
        }
        board.manualOrder[column.id] = issues.map { it.id }.toMutableList()
        store.persist()
        val (first, filteredOut, third) = issues
        val reorder = "/api/ui/boards/${board.id}/cards/reorder"
        mockMvc.perform(
            post(reorder).cookie(*session).contentType(MediaType.APPLICATION_JSON)
                .content("""{"colId":"${column.id}","issueId":"${first.id}","targetIssueId":"${third.id}","placement":"after"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.ok").value(true))

        store.reloadFromDb()
        val reloaded = store.projectBoards(project.id).single()
        assertThat(reloaded.manualOrder[column.id]).containsExactly(filteredOut.id, third.id, first.id)

        mockMvc.perform(
            post(reorder).cookie(*session).contentType(MediaType.APPLICATION_JSON)
                .content("""{"colId":"${column.id}","issueId":"${first.id}","targetIssueId":"missing","placement":"before"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.ok").value(false))
        assertThat(reloaded.manualOrder[column.id]).containsExactly(filteredOut.id, third.id, first.id)
    }

    @Test
    fun `REST task creation checks the write scope and project access`() {
        setupOwner()
        val ownerId = store.users.single().id
        val workspaceId = store.workspaces.single().id
        val otherWorkspaceId = requireNotNull(store.createWorkspace(ownerId, "Other").data).id
        val project = requireNotNull(
            store.createProjectFromTemplate(ownerId, workspaceId, "tpl-software", "Import", "IMP", "", false).data
        )
        val other = requireNotNull(
            store.createProjectFromTemplate(ownerId, otherWorkspaceId, "tpl-software", "Other", "OTHER", "", false).data
        )
        val writer = requireNotNull(store.issueToken(ownerId, workspaceId, "Write", "REST API", "scoped_workspace", 7).data)
        val reader = requireNotNull(store.issueToken(ownerId, workspaceId, "Read", "REST API", "read_only", 7).data)
        val viewer = requireNotNull(
            store.createUserAccount(ownerId, workspaceId, "Viewer", "viewer", "viewer@example.com", "", "viewerpass", "viewer").data
        )
        val viewerToken = requireNotNull(store.issueToken(viewer.id, workspaceId, "Viewer", "REST API", "scoped_workspace", 7).data)

        fun create(projectId: String, token: UiToken) = mockMvc.perform(
            post("/api/v1/issues")
                .header("Authorization", "Bearer ${token.tokenValue}")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"projectId":"$projectId","title":"Imported task","typeId":"type-task","tags":["requirements"]}""")
        )

        create(project.id, reader).andExpect(status().isUnauthorized)
        create(project.id, viewerToken).andExpect(status().isForbidden)
        create(other.id, writer).andExpect(status().isNotFound)
        assertThat(store.issues).isEmpty()

        val response = create(project.id, writer)
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.key").value("IMP-1"))
            .andExpect(jsonPath("$.projectId").value(project.id))
            .andReturn().response
        val issue = store.issues.single()
        assertThat(response.getHeader("Location")).isEqualTo("/api/v1/issues/${issue.id}")
        assertThat(issue.history.single().source).isEqualTo("REST API")
        assertThat(jdbc.queryForMap("SELECT actor_id, integration_id, channel, occurred_at FROM integration_audit_events WHERE action = ? AND target_id = ?", "create_issue", issue.id))
            .containsEntry("actor_id", java.util.UUID.fromString(ownerId))
            .containsEntry("integration_id", writer.id)
            .containsEntry("channel", "REST API")
            .containsKey("occurred_at")
        assertThat(issue.tags).containsExactly("requirements")
        mockMvc.perform(get("/api/v1/issues/${issue.id}").header("Authorization", "Bearer ${reader.tokenValue}"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.title").value("Imported task"))
    }

    @Test
    fun `public REST creates once for concurrent retries and edits task relations with scoped permissions`() {
        setupOwner()
        val ownerId = store.users.single().id
        val workspaceId = store.workspaces.single().id
        val project = requireNotNull(store.createProjectFromTemplate(ownerId, workspaceId, "tpl-software", "Open", "OPEN", "", false).data)
        val target = requireNotNull(store.createIssue(ownerId, "UI", project.id, "Link target", typeId = "type-task").data)
        val token = requireNotNull(store.issueToken(ownerId, workspaceId, "REST writer", "REST API", "scoped_workspace", 7).data)
        val bearer = "Bearer ${token.tokenValue}"
        fun create(title: String) = mockMvc.perform(post("/api/v1/issues").header("Authorization", bearer)
            .header("Idempotency-Key", "simultaneous").contentType(MediaType.APPLICATION_JSON)
            .content("""{"projectId":"${project.id}","title":"$title","typeId":"type-task"}""")).andReturn().response

        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        val ready = java.util.concurrent.CountDownLatch(1)
        val responses = try {
            val calls = (1..2).map { pool.submit<Int> { ready.await(); create("Created once").status } }
            ready.countDown()
            calls.map { it.get(10, java.util.concurrent.TimeUnit.SECONDS).toInt() }
        } finally { pool.shutdownNow() }
        assertThat(responses).containsExactlyInAnyOrder(200, 201)
        store.reloadFromDb()
        val issue = store.issues.single { it.id != target.id }
        val repeated = create("Created once")
        assertThat(repeated.getHeader("Idempotency-Replayed")).isEqualTo("true")
        assertThat(create("Different request").status).isEqualTo(409)

        val path = "/api/v1/issues/${issue.id}"
        mockMvc.perform(patch(path).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
            .content("""{"title":"Renamed","customFields":{"cf-points":2.5},"tags":["backend"]}"""))
            .andExpect(status().isOk).andExpect(jsonPath("$.customFields.cf-points").value(2.5))
        mockMvc.perform(patch("$path/archive").header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
            .content("""{"archived":true}""")).andExpect(status().isOk).andExpect(jsonPath("$.archived").value(true))
        val comment = mockMvc.perform(post("$path/comments").header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
            .content("""{"text":"Original"}""")).andExpect(status().isCreated).andReturn().response
        val commentId = objectMapper.readTree(comment.contentAsByteArray).path("id").asString()
        mockMvc.perform(patch("$path/comments/$commentId").header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
            .content("""{"text":"Edited"}""")).andExpect(status().isOk).andExpect(jsonPath("$.text").value("Edited"))
        val link = mockMvc.perform(post("$path/links").header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
            .content("""{"targetIssueId":"${target.id}","linkTypeId":"${project.linkTypes.first().id}"}"""))
            .andExpect(status().isCreated).andReturn().response
        val linkId = objectMapper.readTree(link.contentAsByteArray).path("id").asString()
        mockMvc.perform(delete("$path/links/$linkId").header("Authorization", bearer)).andExpect(status().isNoContent)
        mockMvc.perform(delete("$path/comments/$commentId").header("Authorization", bearer)).andExpect(status().isNoContent)
    }

    @Test
    fun `rule columns use ordered intervals and list moves preserve unrelated values`() {
        setupOwner()
        val owner = store.users.single().id
        val workspace = store.workspaces.single().id
        val project = requireNotNull(store.createProjectFromTemplate(owner, workspace, "tpl-software", "Board", "BOARD", "", false).data)
        val issue = requireNotNull(store.createIssue(owner, "UI", project.id, "Move", typeId = "type-task",
            customFields = mapOf("cf-points" to 2, "cf-envs" to listOf("env-local", "env-prod"))).data)
        val multi = requireNotNull(store.createBoard(owner, project.id, "Environments", "custom_field", "cf-envs").data)
        val local = multi.columns.single { it.value == "env-local" }
        val staging = multi.columns.single { it.value == "env-staging" }
        val prod = multi.columns.single { it.value == "env-prod" }
        assertThat(store.moveCard(owner, "UI", multi.id, issue.id, local.id, staging.id).data?.customFields?.get("cf-envs"))
            .isEqualTo(listOf("env-prod", "env-staging"))
        assertThat(store.getColumnIssues(owner, multi, prod).map { it.id }).contains(issue.id)

        val large = UiBoardColumn("large", "Large", conditions = listOf(UiBoardCondition("cf-points", "gte", 3)),
            dropActions = listOf(UiBoardDropAction("cf-points", 4)))
        val fallback = UiBoardColumn("other", "Other")
        val rules = requireNotNull(store.createBoard(owner, project.id, "Rules", "custom_rules", null,
            listOf(large, fallback), filterConditions = listOf(UiBoardCondition("cf-points", "lt", 4))).data)
        assertThat(store.dropPreviewText(owner, rules, fallback).first).isFalse()
        assertThat(store.moveCard(owner, "UI", rules.id, issue.id, fallback.id, large.id).ok).isTrue()
        assertThat(store.getIssueById(issue.id)?.customFields?.get("cf-points")).isEqualTo(4)
        assertThat(store.getColumnIssues(owner, rules, large)).isEmpty()
    }

    @Test
    fun `REST administration intersects token scope with current workspace role`() {
        setupOwner()
        val ownerId = store.users.single().id
        val workspaceId = store.workspaces.single().id
        val otherWorkspaceId = requireNotNull(store.createWorkspace(ownerId, "Other workspace").data).id
        val admin = requireNotNull(store.createUserAccount(ownerId, workspaceId, "Admin", "admin", "admin@example.com", "", "adminpass", "workspace_admin").data)
        val writer = requireNotNull(store.issueToken(admin.id, workspaceId, "Writer", "REST API", "scoped_workspace", 7).data)
        val token = requireNotNull(store.issueToken(admin.id, workspaceId, "Admin", "REST API", "admin", 7).data)

        fun createProject(workspace: String, credential: UiToken) = mockMvc.perform(
            post("/api/v1/workspaces/$workspace/projects").header("Authorization", "Bearer ${credential.tokenValue}")
                .contentType(MediaType.APPLICATION_JSON).content("""{"name":"Test project","key":"TEST"}""")
        )

        createProject(workspaceId, writer).andExpect(status().isUnauthorized)
        createProject(otherWorkspaceId, token).andExpect(status().isNotFound)
        createProject(workspaceId, token).andExpect(status().isCreated)
        val project = store.projects.single()
        assertThat(jdbc.queryForObject("SELECT integration_id FROM integration_audit_events WHERE action = ? AND target_id = ?", String::class.java, "create_project", project.id))
            .isEqualTo(token.id)
        check(store.setUserWorkspaceAccess(ownerId, workspaceId, admin.id, "member").ok)
        mockMvc.perform(patch("/api/v1/projects/${project.id}").header("Authorization", "Bearer ${token.tokenValue}")
            .contentType(MediaType.APPLICATION_JSON).content("""{"name":"Denied update"}"""))
            .andExpect(status().isForbidden)
    }

    @Test
    fun `REST integration token lists matching tasks within its workspace and can be revoked`() {
        val session = setupOwner()
        val userId = store.users.single().id
        val workspaceId = store.workspaces.single().id
        val otherWorkspaceId = requireNotNull(store.createWorkspace(userId, "Other").data).id

        fun createIssue(workspace: String, key: String, title: String): UiIssue {
            val project = requireNotNull(
                store.createProjectFromTemplate(userId, workspace, "tpl-software", key, key, "", isPrivate = false).data
            )
            return requireNotNull(store.createIssue(userId, "UI", project.id, title, typeId = "type-task").data)
        }

        val todo = createIssue(workspaceId, "ONE", "Visible task")
        val archived = createIssue(workspaceId, "TWO", "Archived task")
        val other = createIssue(otherWorkspaceId, "OTHER", "Outside token scope")
        check(store.updateIssue(userId, "UI", archived.id, mapOf("archived" to true)).ok)
        val token = requireNotNull(store.issueToken(userId, workspaceId, "Read", "REST API", "read_only", 7).data)
        val mcpToken = requireNotNull(store.issueToken(userId, workspaceId, "MCP", "MCP", "read_only", 7).data)
        val bearer = "Bearer ${token.tokenValue}"

        mockMvc.perform(get("/api/v1/issues").param("statusId", "st-todo").param("size", "1").header("Authorization", bearer))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items[0].id").value(todo.id))
            .andExpect(jsonPath("$.totalElements").value(1))

        mockMvc.perform(get("/api/v1/issues").param("includeArchived", "true").header("Authorization", bearer))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.totalElements").value(2))

        mockMvc.perform(get("/api/v1/issues/${todo.id}").header("Authorization", bearer))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.title").value("Visible task"))

        mockMvc.perform(get("/api/v1/issues/${other.id}").header("Authorization", bearer))
            .andExpect(status().isNotFound)
        mockMvc.perform(get("/api/v1/issues").header("Authorization", "Bearer ${mcpToken.tokenValue}"))
            .andExpect(status().isUnauthorized)

        mockMvc.perform(post("/api/ui/tokens/${token.id}/revoke").cookie(*session))
            .andExpect(status().isOk)
        mockMvc.perform(get("/api/v1/issues").header("Authorization", bearer))
            .andExpect(status().isUnauthorized)
    }

    @Test
    fun `typed field filters search persisted values only within accessible projects`() {
        setupOwner()
        val ownerId = store.users.single().id
        val workspaceId = store.workspaces.single().id
        val visible = requireNotNull(store.createProjectFromTemplate(ownerId, workspaceId, "tpl-software", "Open", "OPEN", "", false).data)
        val closed = requireNotNull(store.createProjectFromTemplate(ownerId, workspaceId, "tpl-software", "Private", "PRIVATE", "", true).data)
        val viewer = requireNotNull(store.createUserAccount(ownerId, workspaceId, "Viewer", "viewer", "viewer@example.invalid", "", "viewerpass", "viewer").data)
        val token = requireNotNull(store.issueToken(viewer.id, workspaceId, "REST read", "REST API", "read_only", 7).data)
        val match = requireNotNull(store.createIssue(ownerId, "UI", visible.id, "A release", typeId = "type-task",
            customFields = mapOf("cf-points" to 2.75, "cf-envs" to listOf("env-staging", "env-prod"), "cf-needs-docs" to true)).data)
        val archived = requireNotNull(store.createIssue(ownerId, "UI", visible.id, "Another release", typeId = "type-task",
            customFields = mapOf("cf-points" to 2.1), tags = listOf(" release work ")).data)
        check(store.updateIssue(ownerId, "UI", archived.id, mapOf("archived" to true)).ok)
        check(store.createIssue(ownerId, "UI", closed.id, "Secret release", typeId = "type-task", customFields = mapOf("cf-points" to 3)).ok)
        store.reloadFromDb()
        assertThat(store.getIssueById(match.id)?.customFields).containsEntry("cf-points", 2.75)
            .containsEntry("cf-envs", listOf("env-staging", "env-prod"))
        assertThat(jdbc.queryForObject("SELECT payload_json FROM issues WHERE id = ?", String::class.java, match.id)).doesNotContain("customFields")

        fun search(field: String, operator: String, value: String) = mockMvc.perform(
            get("/api/v1/issues").header("Authorization", "Bearer ${token.tokenValue}")
                .param("q", "release").param("fieldId", field).param("fieldOperator", operator).param("fieldValue", value)
        )
        search("cf-points", "gt", "2.5").andExpect(status().isOk).andExpect(jsonPath("$.totalElements").value(1))
            .andExpect(jsonPath("$.items[0].id").value(match.id))
        search("cf-envs", "contains", "env-prod").andExpect(status().isOk).andExpect(jsonPath("$.totalElements").value(1))
        search("cf-needs-docs", "eq", "true").andExpect(status().isOk).andExpect(jsonPath("$.totalElements").value(1))
        mockMvc.perform(get("/api/v1/issues").header("Authorization", "Bearer ${token.tokenValue}")
            .param("archivedOnly", "true").param("typeId", "type-task").param("tag", "#Release work"))
            .andExpect(status().isOk).andExpect(jsonPath("$.items[0].id").value(archived.id))
        mockMvc.perform(get("/api/v1/issues").header("Authorization", "Bearer ${token.tokenValue}").param("tag", "release work"))
            .andExpect(status().isOk).andExpect(jsonPath("$.totalElements").value(0))
    }

    @Test
    fun `checklists persist and reject stale edits and read only access`() {
        val session = setupOwner()
        val ownerId = store.users.single().id
        val workspaceId = store.workspaces.single().id
        val project = requireNotNull(store.createProjectFromTemplate(ownerId, workspaceId, "tpl-software", "Open", "OPEN", "", false).data)
        val issue = requireNotNull(store.createIssue(ownerId, "UI", project.id, "Checklist task", typeId = "type-task").data)
        val viewer = requireNotNull(store.createUserAccount(ownerId, workspaceId, "Viewer", "viewer", "viewer@example.invalid", "", "viewerpass", "viewer").data)
        val viewerToken = requireNotNull(store.issueToken(viewer.id, workspaceId, "REST view", "REST API", "scoped_workspace", 7).data)
        val body = """{"expectedUpdatedAt":"${issue.updatedAt}","checklists":[{"title":"Build","items":[{"text":"Compile","done":true}]},{"title":"Release"}]}"""
        val web = "/api/ui/issues/${issue.id}/checklists"
        val api = "/api/v1/issues/${issue.id}/checklists"
        fun save() = mockMvc.perform(put(web).cookie(*session).contentType(MediaType.APPLICATION_JSON).content(body))
        save().andExpect(status().isOk).andExpect(jsonPath("$.data.checklists[0].items[0].done").value(true))
        save().andExpect(status().isConflict)
        store.reloadFromDb()
        mockMvc.perform(get(api).header("Authorization", "Bearer ${viewerToken.tokenValue}"))
            .andExpect(status().isOk).andExpect(jsonPath("$.checklists.length()").value(2))
        mockMvc.perform(put(api).header("Authorization", "Bearer ${viewerToken.tokenValue}")
            .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden)
    }

    @Test
    fun `type settings enforce field values workflow and both sides of hierarchy`() {
        val session = setupOwner()
        val ownerId = store.users.single().id
        val workspaceId = store.workspaces.single().id
        val project = requireNotNull(store.createProjectFromTemplate(ownerId, workspaceId, "tpl-software", "Rules", "RULE", "", false).data)
        mockMvc.perform(patch("/api/ui/projects/${project.id}/fields/cf-points").cookie(*session)
            .contentType(MediaType.APPLICATION_JSON)
            .content("""{"name":"Estimate","description":"Hours","required":true,"applicableTypeIds":["type-task"],"defaultValue":3.5}"""))
            .andExpect(status().isOk).andExpect(jsonPath("$.data.defaultValue").value(3.5))
        mockMvc.perform(patch("/api/ui/projects/${project.id}/types/type-task").cookie(*session)
            .contentType(MediaType.APPLICATION_JSON)
            .content("""{"initialStatusId":"st-todo","requiredOnCreate":["description"],"allowedChildTypeIds":["type-task","type-subtask"],
                "transitions":[{"fromStatusId":"st-todo","toStatusId":"st-in-progress","requiredFieldIds":["dueDate"]}]}"""))
            .andExpect(status().isOk)
        store.reloadFromDb()
        val missing = store.createIssue(ownerId, "UI", project.id, "No description", typeId = "type-task")
        assertThat(missing.missingFields.map { it.id }).containsExactly("description")
        assertThat(store.createIssue(ownerId, "UI", project.id, "Wrong estimate", "Description", typeId = "type-task",
            customFields = mapOf("cf-points" to "3.5")).ok).isFalse()
        val parent = requireNotNull(store.createIssue(ownerId, "UI", project.id, "Parent", "Description", typeId = "type-task").data)
        val child = requireNotNull(store.createIssue(ownerId, "UI", project.id, "Child", "Description", typeId = "type-task", parentId = parent.id).data)
        assertThat(parent.customFields).containsEntry("cf-points", 3.5)
        assertThat(store.updateIssue(ownerId, "UI", parent.id, mapOf("parentId" to child.id)).ok).isFalse()
        assertThat(store.updateIssue(ownerId, "UI", parent.id, mapOf("typeId" to "type-subtask")).ok).isFalse()
        assertThat(store.updateIssueType(ownerId, project.id, "type-task", UiIssueTypePatch(allowedChildTypeIds = emptyList())).ok).isFalse()
        assertThat(store.updateIssue(ownerId, "UI", child.id, mapOf("parentId" to null)).data?.parentId).isNull()
        assertThat(store.updateIssue(ownerId, "UI", parent.id, mapOf("typeId" to "type-subtask")).ok).isTrue()

        val board = store.projectBoards(project.id).single()
        val from = board.columns.first { it.value == "st-todo" }.id
        val to = board.columns.first { it.value == "st-in-progress" }.id
        assertThat(store.moveCard(ownerId, "UI", board.id, child.id, from, to).missingFields.map { it.id }).containsExactly("dueDate")
        val token = requireNotNull(store.issueToken(ownerId, workspaceId, "REST", "REST API", "scoped_workspace", 7).data)
        mockMvc.perform(patch("/api/v1/issues/${child.id}/status").header("Authorization", "Bearer ${token.tokenValue}")
            .contentType(MediaType.APPLICATION_JSON).content("""{"statusId":"st-in-progress","dueDate":"2026-12-30"}"""))
            .andExpect(status().isOk).andExpect(jsonPath("$.statusId").value("st-in-progress"))
    }

    @Test
    fun `project scope protects REST lists, object IDs and MCP operations`() {
        setupOwner()
        val owner = store.users.single().id
        val workspace = store.workspaces.single().id
        fun project(name: String) = requireNotNull(store.createProjectFromTemplate(owner, workspace, "tpl-software", name, name, "", false).data)
        val allowed = project("ALLOW")
        val excluded = project("OTHER")
        val inaccessible = requireNotNull(store.createIssue(owner, "UI", excluded.id, "Excluded", typeId = "type-task").data)
        val rest = requireNotNull(store.issueToken(owner, workspace, "Limited REST", "REST API", "admin", 7, listOf(allowed.id)).data)
        val mcp = requireNotNull(store.issueToken(owner, workspace, "Limited MCP", "MCP", "scoped_workspace", 7, listOf(allowed.id)).data)
        val mcpVerifier = applicationContext.getBean(ru.ravel.ultasker.mcp.McpTokenVerifier::class.java)
        val tools = applicationContext.getBean(ru.ravel.ultasker.mcp.McpToolExecutor::class.java)
        store.reloadFromDb()
        val bearer = "Bearer ${rest.tokenValue}"
        mockMvc.perform(get("/api/v1/workspaces/$workspace/projects").header("Authorization", bearer))
            .andExpect(status().isOk).andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].id").value(allowed.id))
        mockMvc.perform(get("/api/v1/issues/${inaccessible.id}").header("Authorization", bearer))
            .andExpect(status().isNotFound)
        mockMvc.perform(get("/api/v1/projects/${excluded.id}/boards").header("Authorization", bearer))
            .andExpect(status().isNotFound)
        mockMvc.perform(get("/api/v1/projects/${allowed.id}/boards").header("Authorization", bearer))
            .andExpect(status().isOk).andExpect(jsonPath("$.totalElements").value(1))
        mockMvc.perform(post("/api/v1/projects/${allowed.id}/canvases").header("Authorization", bearer)
            .contentType(MediaType.APPLICATION_JSON).content("""{"name":"External canvas"}"""))
            .andExpect(status().isCreated).andExpect(jsonPath("$.name").value("External canvas"))
        val ctx = mcpVerifier.authenticate("Bearer ${mcp.tokenValue}")
        assertThat(tools.executeTool(ctx, "get_project_schema", mapOf("projectId" to excluded.id)).isError).isTrue()
        assertThat(tools.executeTool(ctx, "get_issue", mapOf("issueId" to inaccessible.id)).isError).isTrue()
        assertThat(tools.executeTool(ctx, "get_project_schema", mapOf("projectId" to allowed.id)).isError).isFalse()
    }

    @Test
    fun `sticky conversion survives retry and keeps its original location across projects`() {
        val session = setupOwner()
        val owner = store.users.single().id
        val workspace = store.workspaces.single().id
        fun project(name: String) = requireNotNull(store.createProjectFromTemplate(owner, workspace, "tpl-software", name, name, "", false).data)
        val source = project("DRAW")
        val target = project("TASK")
        val canvas = requireNotNull(store.createCanvas(owner, source.id, "Canvas").data)
        canvas.nodes += UiCanvasNode("sticky", "sticky", 40, 90, text = "Original note")
        store.persist()
        val path = "/api/ui/canvases/${canvas.id}/nodes/sticky/convert-to-issue"
        fun convert(title: String, type: String) = mockMvc.perform(post(path).cookie(*session).contentType(MediaType.APPLICATION_JSON)
            .content("""{"projectId":"${target.id}","title":"$title","typeId":"$type","description":"Edited note","tags":["canvas"]}"""))
        convert("Rejected", "missing-type").andExpect(status().isBadRequest)
        assertThat(canvas.nodes.single().linkedIssueId).isNull()
        assertThat(store.issues).isEmpty()
        convert("Converted", "type-task").andExpect(status().isOk).andExpect(jsonPath("$.data.projectId").value(target.id))
        val createdId = store.issues.single().id
        store.reloadFromDb()
        convert("Retry", "type-task").andExpect(status().isOk).andExpect(jsonPath("$.replayed").value(true)).andExpect(jsonPath("$.data.id").value(createdId))
        assertThat(store.issues).hasSize(1)
        val node = store.canvases.first { it.id == canvas.id }.nodes.single()
        assertThat(listOf(node.x, node.y)).containsExactly(40, 90)
        assertThat(node.linkedIssueId).isEqualTo(createdId)
    }

    @Test
    fun `dictionary changes preserve IDs and archive replaces defaults without losing issue values`() {
        setupOwner()
        val owner = store.users.single().id
        val workspace = store.workspaces.single().id
        val project = requireNotNull(store.createProjectFromTemplate(owner, workspace, "tpl-software", "RULE", "RULE", "", false).data)
        val issue = requireNotNull(store.createIssue(owner, "UI", project.id, "Old value", typeId = "type-task").data)
        val board = store.projectBoards(project.id).single()
        val columnId = board.columns.first { it.value == issue.statusId }.id
        val renamed = store.saveStatus(owner, project.id, issue.statusId, "Ready", null, null)
        assertThat(renamed.data?.id).isEqualTo(issue.statusId)
        assertThat(board.columns.first { it.id == columnId }.title).isEqualTo("Ready")
        assertThat(store.toggleStatusArchive(owner, project.id, issue.statusId).ok).isFalse()
        assertThat(store.toggleStatusArchive(owner, project.id, issue.statusId, "st-in-progress").ok).isTrue()
        assertThat(store.getIssueById(issue.id)?.statusId).isEqualTo(issue.statusId)
        assertThat(store.createIssue(owner, "UI", project.id, "New", typeId = "type-task").data?.statusId).isEqualTo("st-in-progress")
    }

    private fun setupOwner(
        handle: String = "owner",
        password: String = "ownerpass",
        workspaceName: String = "Main"
    ): Array<Cookie> {
        val result = mockMvc.perform(
            post("/api/auth/setup")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """{
                        "name":"System Owner",
                        "handle":"$handle",
                        "email":"$handle@example.com",
                        "password":"$password",
                        "workspaceName":"$workspaceName"
                    }"""
                )
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.ok").value(true))
            .andReturn()
        val cookies = result.response.cookies
        assertThat(cookies).isNotEmpty()
        return cookies
    }

    private fun loginAs(username: String, password: String): Array<Cookie> {
        val result = mockMvc.perform(
            post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"username":"$username","password":"$password"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.ok").value(true))
            .andReturn()
        val cookies = result.response.cookies
        assertThat(cookies).isNotEmpty()
        return cookies
    }

    @Test
    fun `fresh system starts empty with needsSetup true and no demo data`() {
        assertThat(store.users).isEmpty()
        assertThat(store.workspaces).isEmpty()
        assertThat(store.projects).isEmpty()
        assertThat(store.issues).isEmpty()

        mockMvc.perform(get("/api/auth/me"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.authenticated").value(false))
            .andExpect(jsonPath("$.needsSetup").value(true))
            .andExpect(jsonPath("$.demoAccounts").doesNotExist())

        mockMvc.perform(get("/api/ui/state"))
            .andExpect(status().isUnauthorized)

        mockMvc.perform(get("/login"))
            .andExpect(status().isOk)
            .andExpect(forwardedUrl("/index.html"))
    }

    @Test
    fun `initial setup creates owner and blocks repeated setup`() {
        val session = setupOwner()

        val body = mockMvc.perform(get("/api/ui/state").cookie(*session))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.currentUser.handle").value("owner"))
            .andExpect(jsonPath("$.canAdminWorkspace").value(true))
            .andExpect(jsonPath("$.projects").isEmpty)
            .andReturn()
            .response
            .contentAsString

        assertThat(body).doesNotContain("passwordHash")

        // Repeated setup must return 409 Conflict
        mockMvc.perform(
            post("/api/auth/setup")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """{
                        "name":"Second",
                        "handle":"second",
                        "email":"second@example.com",
                        "password":"secret",
                        "workspaceName":"Other"
                    }"""
                )
        )
            .andExpect(status().isConflict)

        // Logout invalidates session
        mockMvc.perform(post("/api/auth/logout").cookie(*session))
            .andExpect(status().isOk)

        mockMvc.perform(get("/api/ui/state").cookie(*session))
            .andExpect(status().isUnauthorized)
    }

    @Test
    fun `project creation, workflow required field validation, and account RBAC work end-to-end`() {
        val ownerSession = setupOwner()
        val wsId = store.workspaces.first().id

        // Create a private project from software template
        mockMvc.perform(
            post("/api/ui/workspaces/$wsId/projects")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"Core Service","key":"SRV","templateId":"tpl-software","isPrivate":true}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.ok").value(true))

        val project = store.projects.first()
        val board = store.boards.first { it.projectId == project.id }
        val todoCol = board.columns.first { it.value == "st-todo" }
        val inProgressCol = board.columns.first { it.value == "st-in-progress" }

        // Create a Bug without assignee -> moving to In Progress must return 422 requiring assigneeId
        mockMvc.perform(
            post("/api/ui/issues")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"projectId":"${project.id}","title":"Fix auth","typeId":"type-bug"}""")
        )
            .andExpect(status().isOk)

        val issue = store.issues.first()
        mockMvc.perform(
            post("/api/ui/boards/${board.id}/move")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"issueId":"${issue.id}","fromColId":"${todoCol.id}","toColId":"${inProgressCol.id}"}""")
        )
            .andExpect(status().isUnprocessableContent)
            .andExpect(jsonPath("$.ok").value(false))
            .andExpect(jsonPath("$.missingFields[0].id").value("assigneeId"))

        // Create a member account, grant viewer access on private project, verify login, then disable
        mockMvc.perform(
            post("/api/ui/accounts")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """{
                        "name":"Developer One",
                        "handle":"dev1",
                        "email":"dev1@example.com",
                        "title":"Engineer",
                        "password":"devpass",
                        "workspaceRole":"member"
                    }"""
                )
        )
            .andExpect(status().isOk)

        val dev = store.findUserByLogin("dev1")!!
        assertThat(store.canAccessProject(dev.id, project.id)).isFalse()

        mockMvc.perform(
            put("/api/ui/accounts/${dev.id}/project-access")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"projectId":"${project.id}","role":"viewer"}""")
        )
            .andExpect(status().isOk)

        assertThat(store.canAccessProject(dev.id, project.id)).isTrue()

        val devSession = loginAs("dev1@example.com", "devpass")
        mockMvc.perform(get("/api/ui/state").cookie(*devSession))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.canAdminWorkspace").value(false))

        mockMvc.perform(
            put("/api/ui/accounts/${dev.id}")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"Developer One","email":"dev1@example.com","title":"Engineer","enabled":false}""")
        )
            .andExpect(status().isOk)

        mockMvc.perform(
            post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"username":"dev1","password":"devpass"}""")
        )
            .andExpect(status().isUnauthorized)
    }

    @Test
    fun `can create and rename workspace, edit project, and rename canvas`() {
        val ownerSession = setupOwner()

        // Create second workspace and rename it
        mockMvc.perform(
            post("/api/ui/workspaces")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"Team Alpha"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.name").value("Team Alpha"))

        val ws2 = store.workspaces.last()
        mockMvc.perform(
            patch("/api/ui/workspaces/${ws2.id}")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"Team Beta"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.name").value("Team Beta"))
        assertThat(store.getWorkspace(ws2.id)!!.name).isEqualTo("Team Beta")

        // Create project and edit it
        mockMvc.perform(
            post("/api/ui/workspaces/${ws2.id}/projects")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"App","key":"APP","templateId":"tpl-simple"}""")
        )
            .andExpect(status().isOk)

        val proj = store.projects.last()
        mockMvc.perform(
            patch("/api/ui/projects/${proj.id}")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"App Platform","description":"Updated desc","isPrivate":true}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.name").value("App Platform"))
        assertThat(store.getProject(proj.id)!!.isPrivate).isTrue()

        // Create canvas and rename it
        mockMvc.perform(
            post("/api/ui/canvases")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"projectId":"${proj.id}","name":"Draft"}""")
        )
            .andExpect(status().isOk)

        val cv = store.canvases.last()
        mockMvc.perform(
            patch("/api/ui/canvases/${cv.id}")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"Architecture Map"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.name").value("Architecture Map"))
        assertThat(store.canvases.first { it.id == cv.id }.name).isEqualTo("Architecture Map")

        // Add section node and resize it
        mockMvc.perform(
            post("/api/ui/canvases/${cv.id}/nodes")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"kind":"section","x":40,"y":40,"width":300,"height":200}""")
        )
            .andExpect(status().isOk)

        val secNode = store.canvases.first { it.id == cv.id }.nodes.last()
        mockMvc.perform(
            patch("/api/ui/canvases/${cv.id}/nodes/${secNode.id}")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"width":520,"height":360,"expectedVersion":${secNode.version}}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.width").value(520))
            .andExpect(jsonPath("$.data.height").value(360))

        // Issue JWT token and verify a 3-part JWT string is returned
        mockMvc.perform(
            post("/api/ui/workspaces/${ws2.id}/tokens")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"CLI","channel":"REST API","profile":"scoped_workspace","expiresInDays":30}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.tokenValue").isString)

        val issued = store.tokens.first()
        assertThat(issued.tokenValue.split(".")).hasSize(3)

        // Simulate full backend restart by reloading everything from the database
        store.reloadFromDb()
        assertThat(store.users).hasSize(1)
        assertThat(store.workspaces.map { it.name }).contains("Team Beta")
        assertThat(store.projects.map { it.name }).contains("App Platform")
        val reloadedCanvas = store.canvases.first { it.id == cv.id }
        assertThat(reloadedCanvas.name).isEqualTo("Architecture Map")
        val reloadedNode = reloadedCanvas.nodes.first { it.id == secNode.id }
        assertThat(reloadedNode.width).isEqualTo(520)
        assertThat(reloadedNode.height).isEqualTo(360)
        assertThat(store.tokens.first().tokenValue).isEqualTo(issued.tokenValue)

        // Delete token, canvas, project, and workspace and confirm deletion persists in DB
        mockMvc.perform(delete("/api/ui/tokens/${issued.id}").cookie(*ownerSession)).andExpect(status().isOk)
        mockMvc.perform(delete("/api/ui/canvases/${cv.id}").cookie(*ownerSession)).andExpect(status().isOk)
        mockMvc.perform(delete("/api/ui/projects/${proj.id}").cookie(*ownerSession)).andExpect(status().isOk)
        mockMvc.perform(delete("/api/ui/workspaces/${ws2.id}").cookie(*ownerSession)).andExpect(status().isOk)

        store.reloadFromDb()
        assertThat(store.tokens).isEmpty()
        assertThat(store.canvases).isEmpty()
        assertThat(store.projects.none { it.id == proj.id }).isTrue()
        assertThat(store.workspaces.none { it.id == ws2.id }).isTrue()
    }

    @Test
    fun `canvas reorder persists across reload and custom field option archive replaces values`() {
        val ownerSession = setupOwner()
        val ws = store.workspaces.first()

        mockMvc.perform(
            post("/api/ui/workspaces/${ws.id}/projects")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"Canvas Lab","key":"CLB","templateId":"tpl-simple"}""")
        ).andExpect(status().isOk)
        val proj = store.projects.last()

        // Create two additional canvases so we have 3 total (1 default + 2 created)
        mockMvc.perform(
            post("/api/ui/canvases")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"projectId":"${proj.id}","name":"Second"}""")
        ).andExpect(status().isOk)
        mockMvc.perform(
            post("/api/ui/canvases")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"projectId":"${proj.id}","name":"Third"}""")
        ).andExpect(status().isOk)

        val originalIds = store.projectCanvases(proj.id).map { it.id }
        assertThat(originalIds).hasSizeGreaterThanOrEqualTo(2)
        val reversedIds = originalIds.reversed()

        mockMvc.perform(
            patch("/api/ui/projects/${proj.id}/order")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"kind":"CANVASES","itemIds":[${reversedIds.joinToString(",") { "\"$it\"" }}]}""")
        ).andExpect(status().isOk)

        assertThat(store.projectCanvases(proj.id).map { it.id }).containsExactlyElementsOf(reversedIds)
        store.reloadFromDb()
        assertThat(store.projectCanvases(proj.id).map { it.id }).containsExactlyElementsOf(reversedIds)

        // ULT-20: custom field option archive with replacement
        mockMvc.perform(
            post("/api/ui/projects/${proj.id}/fields")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"Среда","type":"single_select","optionsRaw":"Dev, Prod"}""")
        ).andExpect(status().isOk)
        val field = store.getProject(proj.id)!!.customFields.last()
        val devOpt = field.options.first { it.label == "Dev" }
        val prodOpt = field.options.first { it.label == "Prod" }

        mockMvc.perform(
            post("/api/ui/issues")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"projectId":"${proj.id}","title":"Deploy check","customFields":{"${field.id}":"${devOpt.id}"}}""")
        ).andExpect(status().isOk)
        val issueId = store.issues.last().id

        mockMvc.perform(
            post("/api/ui/projects/${proj.id}/fields/${field.id}/options/${devOpt.id}/archive")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"replacementId":"${prodOpt.id}"}""")
        ).andExpect(status().isOk)

        val updatedField = store.getProject(proj.id)!!.customFields.first { it.id == field.id }
        assertThat(updatedField.options.first { it.id == devOpt.id }.archived).isTrue()
        assertThat(store.getIssueById(issueId)!!.customFields[field.id]).isEqualTo(prodOpt.id)

        // Assigning archived option to new issue is rejected
        mockMvc.perform(
            post("/api/ui/issues")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"projectId":"${proj.id}","title":"Invalid archived option","customFields":{"${field.id}":"${devOpt.id}"}}""")
        ).andExpect(status().isBadRequest)
    }

    @Test
    fun `custom error controller renders html for browser and json for api`() {
        mockMvc.perform(
            get("/error")
                .header("Accept", "text/html")
                .requestAttr(jakarta.servlet.RequestDispatcher.ERROR_STATUS_CODE, 404)
                .requestAttr(jakarta.servlet.RequestDispatcher.ERROR_REQUEST_URI, "/missing/page")
        )
            .andExpect(status().isNotFound)
            .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("404")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("/missing/page")))

        mockMvc.perform(
            get("/error")
                .header("Accept", "text/html")
                .requestAttr(jakarta.servlet.RequestDispatcher.ERROR_STATUS_CODE, 503)
                .requestAttr(jakarta.servlet.RequestDispatcher.ERROR_REQUEST_URI, "/projects/ult/boards")
        )
            .andExpect(status().isServiceUnavailable)
            .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("SERVER ERROR")))

        mockMvc.perform(
            get("/error")
                .header("Accept", "application/json")
                .requestAttr(jakarta.servlet.RequestDispatcher.ERROR_STATUS_CODE, 500)
                .requestAttr(jakarta.servlet.RequestDispatcher.ERROR_REQUEST_URI, "/api/ui/state")
        )
            .andExpect(status().isInternalServerError)
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.ok").value(false))
            .andExpect(jsonPath("$.status").value(500))
    }

    @Test
    fun `bulk issues endpoint updates priority assignee tags color archive and delete`() {
        val ownerSession = setupOwner()
        val ws = store.workspaces.first()
        mockMvc.perform(
            post("/api/ui/workspaces/${ws.id}/projects")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"Bulk Lab","key":"BLK","templateId":"tpl-simple"}""")
        ).andExpect(status().isOk)
        val proj = store.projects.last()
        val ownerId = store.users.first().id
        val highPrioId = proj.priorities.first { it.id == "pr-high" }.id

        val createdIds = (1..2).map { idx ->
            mockMvc.perform(
                post("/api/ui/issues")
                    .cookie(*ownerSession)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"projectId":"${proj.id}","title":"Bulk item $idx"}""")
            ).andExpect(status().isOk)
            store.issues.first { it.projectId == proj.id && it.title == "Bulk item $idx" }.id
        }
        val idsJson = createdIds.joinToString(",") { "\"$it\"" }

        // 1. Set priority
        mockMvc.perform(
            post("/api/ui/projects/${proj.id}/issues/bulk")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"issueIds":[$idsJson],"action":"set_priority","priorityId":"$highPrioId"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.ok").value(true))
            .andExpect(jsonPath("$.data.updatedCount").value(2))
        assertThat(createdIds.map { store.getIssueById(it)!!.priorityId }).containsOnly(highPrioId)

        // 2. Set assignee
        mockMvc.perform(
            post("/api/ui/projects/${proj.id}/issues/bulk")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"issueIds":[$idsJson],"action":"set_assignee","assigneeId":"$ownerId"}""")
        ).andExpect(status().isOk)
        assertThat(createdIds.map { store.getIssueById(it)!!.assigneeId }).containsOnly(ownerId)

        // 3. Add and remove tags
        mockMvc.perform(
            post("/api/ui/projects/${proj.id}/issues/bulk")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"issueIds":[$idsJson],"action":"add_tags","tags":["backend","urgent"]}""")
        ).andExpect(status().isOk)
        assertThat(store.getIssueById(createdIds[0])!!.tags).contains("backend", "urgent")

        mockMvc.perform(
            post("/api/ui/projects/${proj.id}/issues/bulk")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"issueIds":[$idsJson],"action":"remove_tags","tags":["urgent"]}""")
        ).andExpect(status().isOk)
        assertThat(store.getIssueById(createdIds[0])!!.tags).containsExactly("backend")

        // 4. Set card color
        mockMvc.perform(
            post("/api/ui/projects/${proj.id}/issues/bulk")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"issueIds":[$idsJson],"action":"set_card_color","cardColor":"#3b82f6"}""")
        ).andExpect(status().isOk)
        assertThat(createdIds.map { store.getIssueById(it)!!.cardColor }).containsOnly("#3b82f6")

        // 5. Archive first issue
        mockMvc.perform(
            post("/api/ui/projects/${proj.id}/issues/bulk")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"issueIds":["${createdIds[0]}"],"action":"archive"}""")
        ).andExpect(status().isOk)
        assertThat(store.getIssueById(createdIds[0])!!.archived).isTrue()

        // 6. Delete both issues
        mockMvc.perform(
            post("/api/ui/projects/${proj.id}/issues/bulk")
                .cookie(*ownerSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"issueIds":[$idsJson],"action":"delete"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.updatedCount").value(2))
        assertThat(createdIds.map { store.getIssueById(it) }).containsOnlyNulls()
    }
}
