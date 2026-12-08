package db.migration

import org.flywaydb.core.api.migration.BaseJavaMigration
import org.flywaydb.core.api.migration.Context
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.SingleConnectionDataSource
import ru.ravel.ultracker.web.CustomFieldStorage
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import java.util.UUID

class V6__migrate_custom_fields_and_index_issues : BaseJavaMigration() {
    override fun migrate(context: Context) {
        val jdbc = JdbcTemplate(SingleConnectionDataSource(context.connection, true))
        val mapper = JsonMapper.builder().build()
        val types = mutableMapOf<UUID, Map<String, String>>()

        jdbc.query("SELECT id, config_json FROM projects") { row, _ ->
            row.getObject("id", UUID::class.java) to (mapper.readTree(row.getString("config_json")) as ObjectNode)
        }.forEach { (id, config) ->
            val definitions = config.remove("customFields") ?: return@forEach
            types[id] = definitions.mapIndexed { position, field ->
                val fieldId = field.path("id").asString()
                val kind = field.path("type").asString()
                CustomFieldStorage.insertDefinition(jdbc, id, fieldId, kind, position, field.toString())
                fieldId to kind
            }.toMap()
            jdbc.update("UPDATE projects SET config_json = ? WHERE id = ?", config.toString(), id)
        }

        jdbc.query("SELECT id, project_id, payload_json FROM issues") { row, _ ->
            Triple(row.getString("id"), row.getObject("project_id", UUID::class.java), mapper.readTree(row.getString("payload_json")) as ObjectNode)
        }.forEach { (id, project, payload) ->
            payload.remove("customFields")?.properties()?.forEach { (fieldId, value) ->
                CustomFieldStorage.insertValue(jdbc, id, fieldId, types[project]?.get(fieldId), value)
            }
            val tags = payload.path("tags").joinToString(" ") { it.asString() }
            jdbc.update("UPDATE issues SET payload_json = ?, search_tags = ? WHERE id = ?", payload.toString(), tags, id)
        }

        if (context.connection.metaData.databaseProductName == "PostgreSQL") {
            jdbc.execute(
                """
                ALTER TABLE issues ADD COLUMN search_vector tsvector GENERATED ALWAYS AS (
                    to_tsvector('simple'::regconfig, issue_key || ' ' || title || ' ' || description || ' ' || search_tags)
                ) STORED
                """.trimIndent()
            )
            jdbc.execute("CREATE INDEX issue_search_vector_idx ON issues USING GIN (search_vector)")
        }
    }
}
