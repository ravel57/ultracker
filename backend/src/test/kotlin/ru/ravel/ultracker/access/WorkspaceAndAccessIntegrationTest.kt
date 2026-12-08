package ru.ravel.ultracker.access

import ru.ravel.ultracker.access.repository.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.http.MediaType
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class WorkspaceAndAccessIntegrationTest {

    @TestConfiguration
    class StubJwtConfig {
        @Bean
        fun jwtDecoder(): JwtDecoder = JwtDecoder { token ->
            Jwt.withTokenValue(token)
                .header("alg", "none")
                .subject("stub")
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(3600))
                .build()
        }
    }

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var projectMemberRepository: ProjectMemberRepository
    @Autowired lateinit var projectRepository: ProjectRepository
    @Autowired lateinit var invitationRepository: WorkspaceInvitationRepository
    @Autowired lateinit var workspaceMemberRepository: WorkspaceMemberRepository
    @Autowired lateinit var workspaceRepository: WorkspaceRepository
    @Autowired lateinit var userRepository: UserRepository

    @BeforeEach
    fun cleanDb() {
        projectMemberRepository.deleteAll()
        projectRepository.deleteAll()
        invitationRepository.deleteAll()
        workspaceMemberRepository.deleteAll()
        workspaceRepository.deleteAll()
        userRepository.deleteAll()
    }

    private fun userJwt(sub: String, email: String, name: String, scopedWorkspaces: List<String>? = null) =
        jwt().jwt { builder ->
            builder
                .subject(sub)
                .claim("email", email)
                .claim("preferred_username", email.substringBefore("@"))
                .claim("name", name)
            if (scopedWorkspaces != null) {
                builder.claim("ultracker_workspaces", scopedWorkspaces)
            }
        }

    @Test
    fun `bootstrap creates first owner workspace and rejects repeat bootstrap`() {
        val petr = userJwt("sub-petr", "petr@ultracker.dev", "Petr Sokolov")

        mockMvc.perform(
            post("/api/v1/bootstrap")
                .with(petr)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"workspaceName":"Engineering","slug":"engineering"}""")
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.slug").value("engineering"))
            .andExpect(jsonPath("$.myRole").value("WORKSPACE_OWNER"))

        mockMvc.perform(
            post("/api/v1/bootstrap")
                .with(petr)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"workspaceName":"Second","slug":"second"}""")
        )
            .andExpect(status().isConflict)
    }

    @Test
    fun `invitation flow and isolation between two workspaces and private project`() {
        val petr = userJwt("sub-petr", "petr@ultracker.dev", "Petr Sokolov")
        val elena = userJwt("sub-elena", "elena@ultracker.dev", "Elena Kuznetsova")
        val outsider = userJwt("sub-other", "other@external.dev", "External User")

        // 1. Petr bootstraps WS-1 and creates WS-2
        val ws1Json = mockMvc.perform(
            post("/api/v1/bootstrap")
                .with(petr)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"workspaceName":"Engineering","slug":"engineering"}""")
        )
            .andExpect(status().isCreated)
            .andReturn().response.contentAsString
        val ws1Id = objectMapper.readTree(ws1Json)["id"].asString()

        val ws2Json = mockMvc.perform(
            post("/api/v1/workspaces")
                .with(petr)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"Personal Lab","slug":"personal-lab"}""")
        )
            .andExpect(status().isCreated)
            .andReturn().response.contentAsString
        val ws2Id = objectMapper.readTree(ws2Json)["id"].asString()

        // 2. Petr creates an open project (ULT) and a private project (SEC) in WS-1, plus LAB in WS-2
        val openProjId = objectMapper.readTree(
            mockMvc.perform(
                post("/api/v1/workspaces/$ws1Id/projects")
                    .with(petr)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"key":"ULT","name":"ULTracker","isPrivate":false}""")
            ).andExpect(status().isCreated).andReturn().response.contentAsString
        )["id"].asString()

        val privateProjId = objectMapper.readTree(
            mockMvc.perform(
                post("/api/v1/workspaces/$ws1Id/projects")
                    .with(petr)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"key":"SEC","name":"Security","isPrivate":true}""")
            ).andExpect(status().isCreated).andReturn().response.contentAsString
        )["id"].asString()

        val ws2ProjId = objectMapper.readTree(
            mockMvc.perform(
                post("/api/v1/workspaces/$ws2Id/projects")
                    .with(petr)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"key":"LAB","name":"Home Lab","isPrivate":false}""")
            ).andExpect(status().isCreated).andReturn().response.contentAsString
        )["id"].asString()

        // 3. Petr invites Elena to WS-1 as MEMBER
        val inviteToken = objectMapper.readTree(
            mockMvc.perform(
                post("/api/v1/workspaces/$ws1Id/invitations")
                    .with(petr)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"email":"elena@ultracker.dev","role":"MEMBER"}""")
            ).andExpect(status().isCreated).andReturn().response.contentAsString
        )["token"].asString()

        // Wrong email cannot accept invitation
        mockMvc.perform(post("/api/v1/invitations/$inviteToken/accept").with(outsider))
            .andExpect(status().isForbidden)

        // Elena accepts invitation
        mockMvc.perform(post("/api/v1/invitations/$inviteToken/accept").with(elena))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.id").value(ws1Id))
            .andExpect(jsonPath("$.myRole").value("MEMBER"))

        // 4. Workspace isolation: Elena only sees WS-1, gets 404 for WS-2 and WS-2's project
        mockMvc.perform(get("/api/v1/workspaces").with(elena))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].id").value(ws1Id))

        mockMvc.perform(get("/api/v1/workspaces/$ws2Id").with(elena))
            .andExpect(status().isNotFound)

        mockMvc.perform(get("/api/v1/projects/$ws2ProjId").with(elena))
            .andExpect(status().isNotFound)

        // 5. Private project isolation: Elena sees ULT, does NOT see SEC even by direct ID
        mockMvc.perform(get("/api/v1/workspaces/$ws1Id/projects").with(elena))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].id").value(openProjId))

        mockMvc.perform(get("/api/v1/projects/$privateProjId").with(elena))
            .andExpect(status().isNotFound)

        // 6. Grant Elena VIEWER on private project SEC -> can read, cannot edit -> revoke -> 404 again
        val elenaUserId = objectMapper.readTree(
            mockMvc.perform(get("/api/v1/me").with(elena)).andReturn().response.contentAsString
        )["id"].asString()

        mockMvc.perform(
            put("/api/v1/projects/$privateProjId/members/$elenaUserId")
                .with(petr)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"role":"VIEWER"}""")
        ).andExpect(status().isOk)

        mockMvc.perform(get("/api/v1/projects/$privateProjId").with(elena))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.myRole").value("VIEWER"))

        mockMvc.perform(
            patch("/api/v1/projects/$privateProjId")
                .with(elena)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"Hacked"}""")
        ).andExpect(status().isForbidden)

        mockMvc.perform(delete("/api/v1/projects/$privateProjId/members/$elenaUserId").with(petr))
            .andExpect(status().isNoContent)

        mockMvc.perform(get("/api/v1/projects/$privateProjId").with(elena))
            .andExpect(status().isNotFound)

        // 7. Scoped JWT for Petr restricted to WS-1 cannot access WS-2
        val petrScopedToWs1 = userJwt("sub-petr", "petr@ultracker.dev", "Petr Sokolov", listOf(ws1Id))
        mockMvc.perform(get("/api/v1/workspaces").with(petrScopedToWs1))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].id").value(ws1Id))

        mockMvc.perform(get("/api/v1/projects/$ws2ProjId").with(petrScopedToWs1))
            .andExpect(status().isNotFound)
    }
}
