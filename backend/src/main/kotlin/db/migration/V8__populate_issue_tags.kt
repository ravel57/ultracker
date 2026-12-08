package db.migration

import org.flywaydb.core.api.migration.BaseJavaMigration
import org.flywaydb.core.api.migration.Context
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.SingleConnectionDataSource
import tools.jackson.databind.json.JsonMapper

class V8__populate_issue_tags : BaseJavaMigration() {
    override fun migrate(context: Context) {
        val jdbc = JdbcTemplate(SingleConnectionDataSource(context.connection, true))
        val mapper = JsonMapper.builder().build()
        jdbc.query("SELECT id, payload_json FROM issues") { row, _ ->
            row.getString("id") to mapper.readTree(row.getString("payload_json")).path("tags")
        }.forEach { (id, tags) ->
            tags.iterator().asSequence().filter { it.isString }.map { it.asString().trim().removePrefix("#").trim().lowercase() }.filter { it.isNotEmpty() }.distinct().forEach { tag ->
                jdbc.update("INSERT INTO issue_tags (issue_id, tag) VALUES (?, ?)", id, tag)
            }
        }
    }
}
