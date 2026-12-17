package ru.ravel.ultasker.web

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.CacheControl
import org.springframework.http.ContentDisposition
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.bind.annotation.*
import org.springframework.web.multipart.MultipartFile
import ru.ravel.ultasker.access.security.UltaskerUserPrincipal
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.Instant
import java.util.UUID

@Tag(name = "UI Attachments", description = "Загрузка и получение изображений для описаний и комментариев")
@SecurityRequirement(name = "sessionCookie")
@RestController
@RequestMapping("/api/ui")
class AttachmentController(
    private val store: UiWorkspaceStore,
    private val jdbc: JdbcTemplate
) {
    companion object {
        private const val MAX_IMAGE_BYTES = 10L * 1024 * 1024 // 10 MB
        private val ALLOWED_CONTENT_TYPES = mapOf(
            "image/png" to ".png",
            "image/jpeg" to ".jpg",
            "image/jpg" to ".jpg",
            "image/gif" to ".gif",
            "image/webp" to ".webp"
        )
    }

    private fun actorId(): String {
        val principal = SecurityContextHolder.getContext().authentication?.principal as? UltaskerUserPrincipal
            ?: throw IllegalStateException("Unauthenticated")
        return principal.userId
    }

    @Operation(summary = "Загрузить изображение для задачи")
    @PostMapping("/issues/{issueId}/attachments", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun uploadIssueImage(
        @PathVariable issueId: String,
        @RequestParam("file") file: MultipartFile
    ): ResponseEntity<Map<String, Any?>> {
        val uid = actorId()
        val issue = store.getIssueById(issueId)
            ?: return ResponseEntity.status(HttpStatus.NOT_FOUND).body(mapOf("ok" to false, "error" to "Задача не найдена."))
        if (!store.canEditProject(uid, issue.projectId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf("ok" to false, "error" to "Нет прав на редактирование задач проекта."))
        }
        if (file.isEmpty) {
            return ResponseEntity.badRequest().body(mapOf("ok" to false, "error" to "Файл пустой."))
        }
        if (file.size > MAX_IMAGE_BYTES) {
            return ResponseEntity.badRequest().body(mapOf("ok" to false, "error" to "Размер изображения не должен превышать 10 МБ."))
        }

        val rawContentType = file.contentType?.lowercase()?.substringBefore(';')?.trim().orEmpty()
        val normalizedType = if (rawContentType == "image/jpg") "image/jpeg" else rawContentType
        val ext = ALLOWED_CONTENT_TYPES[normalizedType]
            ?: return ResponseEntity.badRequest().body(mapOf("ok" to false, "error" to "Поддерживаются только изображения PNG, JPEG, GIF и WebP."))

        val bytes = file.bytes
        if (!matchesImageMagic(normalizedType, bytes)) {
            return ResponseEntity.badRequest().body(mapOf("ok" to false, "error" to "Содержимое файла не соответствует формату изображения."))
        }

        val id = "att-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16)
        val safeName = sanitizeFilename(file.originalFilename, ext)
        val now = Instant.now()

        jdbc.update(
            """
            INSERT INTO issue_attachments (id, project_id, issue_id, filename, content_type, size_bytes, data, uploaded_by, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            id,
            UUID.fromString(issue.projectId),
            issue.id,
            safeName,
            normalizedType,
            bytes.size.toLong(),
            bytes,
            UUID.fromString(uid),
            now.toString()
        )

        val dto = mapOf(
            "id" to id,
            "url" to "/api/ui/attachments/$id",
            "filename" to safeName,
            "contentType" to normalizedType,
            "sizeBytes" to bytes.size.toLong()
        )
        return ResponseEntity.status(HttpStatus.CREATED).body(mapOf("ok" to true, "data" to dto))
    }

    @Operation(summary = "Получить загруженное изображение")
    @GetMapping("/attachments/{attachmentId}")
    fun getAttachment(@PathVariable attachmentId: String): ResponseEntity<ByteArray> {
        val uid = actorId()
        val row = jdbc.query(
            """
            SELECT project_id, filename, content_type, data
            FROM issue_attachments
            WHERE id = ?
            """.trimIndent(),
            { rs, _ ->
                AttachmentRow(
                    projectId = rs.getObject("project_id", UUID::class.java).toString(),
                    filename = rs.getString("filename"),
                    contentType = rs.getString("content_type"),
                    data = rs.getBytes("data")
                )
            },
            attachmentId
        ).firstOrNull() ?: return ResponseEntity.notFound().build()

        if (!store.canAccessProject(uid, row.projectId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build()
        }

        val mediaType = runCatching { MediaType.parseMediaType(row.contentType) }.getOrDefault(MediaType.APPLICATION_OCTET_STREAM)
        val disposition = ContentDisposition.inline()
            .filename(row.filename, StandardCharsets.UTF_8)
            .build()

        return ResponseEntity.ok()
            .contentType(mediaType)
            .cacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePrivate().immutable())
            .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
            .header("X-Content-Type-Options", "nosniff")
            .body(row.data)
    }

    private data class AttachmentRow(
        val projectId: String,
        val filename: String,
        val contentType: String,
        val data: ByteArray
    )

    private fun sanitizeFilename(raw: String?, fallbackExt: String): String {
        val base = (raw ?: "image$fallbackExt")
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[^\\p{L}\\p{N}._-]"), "_")
            .trim('_')
            .ifBlank { "image$fallbackExt" }
        return base.take(180)
    }

    private fun matchesImageMagic(contentType: String, bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        return when (contentType) {
            "image/png" -> bytes.size >= 8 &&
                bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
            "image/jpeg" -> bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
            "image/gif" -> bytes.size >= 6 &&
                bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte() && bytes[3] == '8'.code.toByte()
            "image/webp" -> bytes.size >= 12 &&
                bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
                bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() && bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
            else -> false
        }
    }
}
