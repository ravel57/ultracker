package ru.ravel.ultracker.web

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.time.LocalDate
import java.util.UUID

@Repository
class CustomFieldStorage(private val jdbc: JdbcTemplate, private val mapper: ObjectMapper) {
    fun definitions(): Map<UUID, List<UiCustomField>> =
        jdbc.query("SELECT project_id, definition_json FROM project_custom_fields ORDER BY sort_position") { row, _ ->
            row.getObject("project_id", UUID::class.java) to mapper.readValue(row.getString("definition_json"), UiCustomField::class.java)
        }.groupBy({ it.first }, { it.second })

    fun values(): Map<String, Map<String, Any?>> =
        storedValues().mapValues { (_, fields) -> fields.mapValues { (_, json) -> mapper.readValue(json, Any::class.java) } }

    fun saveDefinitions(projects: List<UiProject>) {
        val existing = jdbc.query(
            "SELECT project_id, definition_json FROM project_custom_fields ORDER BY sort_position"
        ) { row, _ -> row.getObject("project_id", UUID::class.java) to row.getString("definition_json") }
            .groupBy({ it.first }, { it.second })
        for (project in projects) {
            val id = UUID.fromString(project.id)
            val definitions = project.customFields.map(mapper::writeValueAsString)
            if (existing[id].orEmpty() == definitions) continue
            jdbc.update("DELETE FROM project_custom_fields WHERE project_id = ?", id)
            project.customFields.forEachIndexed { index, field ->
                insertDefinition(jdbc, id, field.id, field.type, index, definitions[index])
            }
        }
    }

    fun saveValues(issues: List<UiIssue>, projects: List<UiProject>) {
        val existing = storedValues()
        val fieldTypes = projects.associate { project -> project.id to project.customFields.associate { it.id to it.type } }
        for (issue in issues) {
            val previous = existing[issue.id].orEmpty()
            val updated = issue.customFields.mapValues { (_, value) -> mapper.writeValueAsString(value) }
            previous.keys.minus(updated.keys).forEach { deleteValue(issue.id, it) }
            updated.forEach { (fieldId, json) ->
                if (previous[fieldId] != json) {
                    if (fieldId in previous) deleteValue(issue.id, fieldId)
                    insertValue(jdbc, issue.id, fieldId, fieldTypes[issue.projectId]?.get(fieldId), mapper.readTree(json))
                }
            }
        }
    }

    private fun storedValues(): Map<String, Map<String, String>> =
        jdbc.query("SELECT issue_id, field_id, value_json FROM issue_custom_values") { row, _ ->
            row.getString("issue_id") to (row.getString("field_id") to row.getString("value_json"))
        }.groupBy({ it.first }, { it.second }).mapValues { (_, fields) -> fields.toMap() }

    private fun deleteValue(issueId: String, fieldId: String) {
        jdbc.update("DELETE FROM issue_custom_values WHERE issue_id = ? AND field_id = ?", issueId, fieldId)
    }

    companion object {
        internal fun insertDefinition(jdbc: JdbcTemplate, projectId: UUID, fieldId: String, kind: String, position: Int, json: String) {
            jdbc.update(
                "INSERT INTO project_custom_fields (project_id, field_id, field_type, sort_position, definition_json) VALUES (?, ?, ?, ?, ?)",
                projectId, fieldId, kind, position, json
            )
        }

        internal fun insertValue(jdbc: JdbcTemplate, issueId: String, fieldId: String, kind: String?, value: JsonNode) {
            val text = value.takeIf { it.isString }?.asString()
            val number = if (kind == "number") value.asString().toBigDecimalOrNull()
                ?.takeIf { it.stripTrailingZeros().scale() <= 100 && it.precision() - it.scale().toLong() <= 900 } else null
            val boolean = if (kind == "boolean") value.asString().toBooleanStrictOrNull() else null
            val date = if (kind == "date" && text != null) runCatching { LocalDate.parse(text) }.getOrNull()
                ?.takeIf { it.year in 1..9999 } else null
            val indexedText = text?.takeIf {
                kind in setOf("string", "text", "url", "single_select", "user")
            }
            jdbc.update(
                """
                INSERT INTO issue_custom_values (issue_id, field_id, value_json, text_value, number_value, boolean_value, date_value)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                issueId, fieldId, value.toString(), indexedText, number, boolean, date
            )
            if (kind == "multi_select" && value.isArray) {
                value.filter { it.isString }.map { it.asString() }.filter { it.length <= 64 }.distinct().forEach { option ->
                    jdbc.update("INSERT INTO issue_custom_value_options (issue_id, field_id, option_id) VALUES (?, ?, ?)", issueId, fieldId, option)
                }
            }
        }
    }
}
