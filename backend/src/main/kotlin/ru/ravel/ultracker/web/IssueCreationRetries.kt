package ru.ravel.ultracker.web

import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import ru.ravel.ultracker.common.BadRequestException
import tools.jackson.databind.ObjectMapper
import java.security.MessageDigest
import java.util.HexFormat
import java.util.UUID

data class IssueCreateRetry(val key: String, val fingerprint: String)
data class IssueCreateReceipt(
    val actorId: String,
    val projectId: String,
    val channel: String,
    val retry: IssueCreateRetry,
    val issueId: String
)

class IssueCreateAlreadyRecorded : RuntimeException()

@Component
class IssueCreationRetries(private val jdbc: JdbcTemplate, private val mapper: ObjectMapper) {
    fun request(key: String?, payload: Any): IssueCreateRetry? {
        if (key == null) return null
        if (key.isEmpty() || key.length > 200 || key.any { it !in '!'..'~' }) {
            throw BadRequestException("Ключ идемпотентности должен содержать от 1 до 200 печатных ASCII-символов без пробелов.")
        }
        val fields = canonical(mapper.convertValue(payload, Map::class.java))
        val digest = MessageDigest.getInstance("SHA-256").digest(mapper.writeValueAsBytes(fields))
        return IssueCreateRetry(key, HexFormat.of().formatHex(digest))
    }

    private fun canonical(value: Any?): Any? = when (value) {
        is Map<*, *> -> value.entries.associate { (key, entry) -> key.toString() to canonical(entry) }.toSortedMap()
        is List<*> -> value.map(::canonical)
        else -> value
    }

    fun find(actorId: String, projectId: String, channel: String, key: String): Pair<String, String>? =
        jdbc.query(
            "SELECT issue_id, fingerprint FROM issue_creation_retries WHERE actor_id = ? AND project_id = ? AND channel = ? AND retry_key = ?",
            { row, _ -> row.getString(1) to row.getString(2) }, UUID.fromString(actorId), UUID.fromString(projectId), channel, key
        ).singleOrNull()

    fun record(receipt: IssueCreateReceipt) {
        try {
            jdbc.update(
                "INSERT INTO issue_creation_retries (actor_id, project_id, channel, retry_key, fingerprint, issue_id) VALUES (?, ?, ?, ?, ?, ?)",
                UUID.fromString(receipt.actorId), UUID.fromString(receipt.projectId), receipt.channel,
                receipt.retry.key, receipt.retry.fingerprint, receipt.issueId
            )
        } catch (_: DuplicateKeyException) {
            throw IssueCreateAlreadyRecorded()
        }
    }

    fun clear() { jdbc.update("DELETE FROM issue_creation_retries") }
}
