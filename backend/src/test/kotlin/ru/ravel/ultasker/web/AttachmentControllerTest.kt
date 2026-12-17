package ru.ravel.ultasker.web

import jakarta.servlet.http.Cookie
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.ObjectMapper

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AttachmentControllerTest {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var store: UiWorkspaceStore
    @Autowired lateinit var objectMapper: ObjectMapper

    private val tinyPng = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52
    )

    @BeforeEach
    fun cleanStore() {
        store.clearAll()
    }

    @Test
    fun `upload and retrieve image attachment for issue with access check`() {
        val ownerCookies = setupOwner()
        val ownerId = store.users.single().id
        val workspaceId = store.workspaces.single().id
        val project = requireNotNull(
            store.createProjectFromTemplate(ownerId, workspaceId, "tpl-software", "Media", "MED", "", true).data
        )
        val issue = requireNotNull(store.createIssue(ownerId, "UI", project.id, "Screenshot test", typeId = "type-task").data)

        val pngFile = MockMultipartFile("file", "screen.png", "image/png", tinyPng)
        val uploadRes = mockMvc.perform(
            multipart("/api/ui/issues/${issue.id}/attachments")
                .file(pngFile)
                .cookie(*ownerCookies)
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.ok").value(true))
            .andExpect(jsonPath("$.data.contentType").value("image/png"))
            .andExpect(jsonPath("$.data.filename").value("screen.png"))
            .andReturn()

        val root = objectMapper.readTree(uploadRes.response.contentAsString)
        val url = root.path("data").path("url").asString()
        assertThat(url).startsWith("/api/ui/attachments/att-")

        // Retrieve as authorized user
        val fetched = mockMvc.perform(get(url).cookie(*ownerCookies))
            .andExpect(status().isOk)
            .andExpect(content().contentType("image/png"))
            .andExpect(header().string("X-Content-Type-Options", "nosniff"))
            .andReturn()
        assertThat(fetched.response.contentAsByteArray).isEqualTo(tinyPng)

        // Reject unauthenticated fetch
        mockMvc.perform(get(url))
            .andExpect(status().isUnauthorized)

        // Reject spoofed/non-image file
        val badFile = MockMultipartFile("file", "evil.png", "image/png", "<svg></svg>".toByteArray())
        mockMvc.perform(
            multipart("/api/ui/issues/${issue.id}/attachments")
                .file(badFile)
                .cookie(*ownerCookies)
        )
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.ok").value(false))
    }

    private fun setupOwner(): Array<Cookie> {
        val result = mockMvc.perform(
            post("/api/auth/setup")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """{
                        "name":"System Owner",
                        "handle":"owner",
                        "email":"owner@example.com",
                        "password":"ownerpass",
                        "workspaceName":"Main"
                    }"""
                )
        )
            .andExpect(status().isOk)
            .andReturn()
        return result.response.cookies
    }
}
