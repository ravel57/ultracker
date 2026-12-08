package ru.ravel.ultracker.web

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import ru.ravel.ultracker.common.BadRequestException
import java.time.LocalDate
import java.util.UUID

data class IssueSearchCriteria(
    val query: String? = null,
    val statusId: String? = null,
    val priorityId: String? = null,
    val typeId: String? = null,
    val assigneeId: String? = null,
    val includeArchived: Boolean = false,
    val field: CustomFieldFilter? = null,
    val tag: String? = null,
    val archivedOnly: Boolean = false
)

data class CustomFieldFilter(val id: String, val operator: String, val value: String) {
    companion object {
        fun fromParameters(id: String?, operator: String?, value: String?): CustomFieldFilter? {
            if (id == null && operator == null && value == null) return null
            if (id.isNullOrBlank() || id.length > 64 || value == null) {
                throw BadRequestException("Укажите fieldId и fieldValue для фильтра по полю.")
            }
            if (operator != null && operator !in setOf("eq", "contains", "lt", "lte", "gt", "gte")) {
                throw BadRequestException("Недопустимый fieldOperator.")
            }
            return CustomFieldFilter(id, operator ?: "eq", value)
        }
    }
}

data class IssueSearchResult(val ids: List<String>, val total: Long) {
    fun totalPages(size: Int): Int = ((total + size - 1) / size).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}

@Service
class IssueSearch(jdbc: JdbcTemplate) {
    private val sql = NamedParameterJdbcTemplate(jdbc)
    private val postgres = checkNotNull(jdbc.dataSource).connection.use { it.metaData.databaseProductName == "PostgreSQL" }

    @Transactional(readOnly = true)
    fun find(
        allowedProjects: Collection<UUID>,
        criteria: IssueSearchCriteria,
        offset: Long,
        limit: Int,
        newestFirst: Boolean = false
    ): IssueSearchResult {
        if (allowedProjects.isEmpty()) return IssueSearchResult(emptyList(), 0)
        val params = mutableMapOf<String, Any>("projects" to allowedProjects, "offset" to offset, "limit" to limit)
        val clauses = mutableListOf("i.project_id IN (:projects)")
        fun constrain(parameter: String, column: String, value: String?) {
            if (value == null) return
            params[parameter] = value
            clauses += "i.$column = :$parameter"
        }
        constrain("status", "status_id", criteria.statusId)
        constrain("priority", "priority_id", criteria.priorityId)
        constrain("type", "type_id", criteria.typeId)
        if (criteria.assigneeId == "__none") clauses += "i.assignee_id IS NULL"
        else constrain("assignee", "assignee_id", criteria.assigneeId)
        if (criteria.archivedOnly) clauses += "i.archived"
        else if (!criteria.includeArchived) clauses += "NOT i.archived"
        criteria.tag?.trim()?.removePrefix("#")?.trim()?.lowercase()?.takeIf(String::isNotEmpty)?.let { tag ->
            params["tag"] = tag
            clauses += "EXISTS (SELECT 1 FROM issue_tags t WHERE t.issue_id = i.id AND t.tag = :tag)"
        }
        criteria.query?.trim()?.takeIf(String::isNotEmpty)?.let { query ->
            if (query.length > 500) throw BadRequestException("Поисковый запрос слишком длинный.")
            if (postgres) {
                params["query"] = query
                clauses += """
                    i.search_vector @@ (
                        SELECT to_tsquery('simple', string_agg(quote_literal(term) || ':*', ' & '))
                        FROM unnest(tsvector_to_array(to_tsvector('simple', :query))) AS terms(term)
                    )
                """.trimIndent()
            } else {
                params["query"] = query.likePattern()
                clauses += "LOWER(CONCAT(i.issue_key, ' ', i.title, ' ', i.description, ' ', i.search_tags)) LIKE :query ESCAPE '!'"
            }
        }
        criteria.field?.let { clauses += fieldCondition(it, params) }
        val from = "FROM issues i WHERE " + clauses.joinToString(" AND ", "(", ")")
        val total = sql.queryForObject("SELECT COUNT(*) $from", params, Long::class.java) ?: 0L
        if (total <= offset) return IssueSearchResult(emptyList(), total)
        val order = if (newestFirst) "i.created_at DESC, i.id DESC" else "i.created_at, i.id"
        val ids = sql.queryForList("SELECT i.id $from ORDER BY $order LIMIT :limit OFFSET :offset", params, String::class.java)
        return IssueSearchResult(ids, total)
    }

    private fun fieldCondition(filter: CustomFieldFilter, params: MutableMap<String, Any>): String {
        params["field"] = filter.id
        val checks = mutableListOf<String>()
        val comparison = when (filter.operator) {
            "eq" -> "="
            "lt" -> "<"
            "lte" -> "<="
            "gt" -> ">"
            "gte" -> ">="
            else -> null
        }
        if (comparison != null) {
            filter.value.toBigDecimalOrNull()
                ?.takeIf { it.stripTrailingZeros().scale() <= 100 && it.precision() - it.scale().toLong() <= 900 }
                ?.let {
                    params["number"] = it
                    checks += "(f.field_type = 'number' AND v.number_value $comparison :number)"
                }
            runCatching { LocalDate.parse(filter.value) }.getOrNull()?.takeIf { it.year in 1..9999 }?.let {
                params["date"] = it
                checks += "(f.field_type = 'date' AND v.date_value $comparison :date)"
            }
        }
        if (filter.operator == "eq") {
            filter.value.toBooleanStrictOrNull()?.let {
                params["boolean"] = it
                checks += "(f.field_type = 'boolean' AND v.boolean_value = :boolean)"
            }
            params["text"] = filter.value
            checks += "(f.field_type IN ('string', 'text', 'url', 'user', 'single_select') AND v.text_value = :text)"
        }
        if (filter.operator == "contains") {
            params["textLike"] = filter.value.likePattern()
            checks += "(f.field_type IN ('string', 'text', 'url') AND LOWER(v.text_value) LIKE :textLike ESCAPE '!')"
        }
        if (filter.operator in setOf("eq", "contains")) {
            params["option"] = filter.value
            checks += """
                (f.field_type = 'multi_select' AND EXISTS (
                    SELECT 1 FROM issue_custom_value_options o
                    WHERE o.issue_id = v.issue_id AND o.field_id = v.field_id AND o.option_id = :option
                ))
            """.trimIndent()
        }
        if (checks.isEmpty()) throw BadRequestException("Укажите число или дату для сравнения.")
        return """
            EXISTS (
                SELECT 1 FROM issue_custom_values v
                JOIN project_custom_fields f ON f.project_id = i.project_id AND f.field_id = v.field_id
                WHERE v.issue_id = i.id AND v.field_id = :field AND ${checks.joinToString(" OR ", "(", ")")}
            )
        """.trimIndent()
    }

    private fun String.likePattern() = "%" + lowercase().replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%"
}
