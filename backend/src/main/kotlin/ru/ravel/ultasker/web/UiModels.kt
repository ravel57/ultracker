package ru.ravel.ultasker.web

import com.fasterxml.jackson.annotation.JsonIgnore
import io.swagger.v3.oas.annotations.media.Schema

data class UiUser(
    val id: String,
    var name: String,
    var handle: String,
    var email: String,
    var initials: String,
    var title: String,
    @JsonIgnore
    var passwordHash: String = "",
    var enabled: Boolean = true
)

data class UiWorkspaceMember(
    val userId: String,
    var role: String // workspace_owner, workspace_admin, member, viewer
)

data class UiProjectMember(
    val userId: String,
    var role: String // project_admin, member, viewer
)

data class UiStatus(
    val id: String,
    var name: String,
    var color: String,
    val category: String,
    var order: Int,
    var archived: Boolean = false
)

data class UiPriority(
    val id: String,
    val name: String,
    var order: Int,
    var archived: Boolean = false
)

data class UiFieldOption(
    val id: String,
    val label: String,
    var archived: Boolean = false
)

data class UiCustomField(
    val id: String,
    var name: String,
    var description: String,
    val type: String, // string, text, number, boolean, date, single_select, multi_select, user, url, computed
    var required: Boolean = false,
    val applicableTypeIds: List<String> = emptyList(),
    val defaultValue: Any? = null,
    val options: MutableList<UiFieldOption> = mutableListOf(),
    var archived: Boolean = false,
    var sourceField: String? = null, // title, description, key, tags (for computed)
    var pattern: String? = null, // RegExp (for computed)
    var groupIndex: Int = 1,
    var fallbackValue: String? = null
)

data class UiTransition(
    val fromStatusId: String,
    val toStatusId: String,
    val requiredFieldIds: List<String> = emptyList()
)

data class UiIssueType(
    val id: String,
    val name: String,
    val color: String,
    val initialStatusId: String,
    val allowedChildTypeIds: List<String> = emptyList(),
    val transitions: MutableList<UiTransition> = mutableListOf(),
    var archived: Boolean = false,
    val requiredOnCreate: List<String> = emptyList()
)

data class UiIssueTypePatch(
    val name: String? = null,
    val color: String? = null,
    val initialStatusId: String? = null,
    val requiredOnCreate: List<String>? = null,
    val transitions: List<UiTransition>? = null,
    val allowedChildTypeIds: List<String>? = null
)

data class UiLinkType(
    val id: String,
    val name: String,
    val forwardLabel: String,
    val inverseLabel: String,
    val symmetric: Boolean = false,
    var archived: Boolean = false
)

data class UiProjectTemplate(
    val id: String,
    val name: String,
    val description: String,
    val statuses: List<UiStatus>,
    val priorities: List<UiPriority>,
    val issueTypes: List<UiIssueType>,
    val customFields: List<UiCustomField>,
    val linkTypes: List<UiLinkType>
)

data class UiWorkspace(
    val id: String,
    var name: String,
    var slug: String,
    var ownerId: String,
    val members: MutableList<UiWorkspaceMember>,
    val templates: MutableList<UiProjectTemplate>
)

data class UiProject(
    val id: String,
    val workspaceId: String,
    val key: String,
    var name: String,
    var description: String,
    var isPrivate: Boolean,
    val members: MutableList<UiProjectMember>,
    val statuses: MutableList<UiStatus>,
    val priorities: MutableList<UiPriority>,
    val issueTypes: MutableList<UiIssueType>,
    val customFields: MutableList<UiCustomField>,
    val linkTypes: MutableList<UiLinkType>,
    var nextIssueNumber: Int = 1,
    var defaultTypeId: String? = null,
    var defaultPriorityId: String? = null,
    var slug: String = key.lowercase(),
    var sortOrder: Int = 0
)

enum class UiProjectOrder { FIELDS, STATUSES, PRIORITIES, TYPES, TRANSITIONS, BOARDS, CANVASES, LINK_TYPES }

private val cyrillicTranslitMap = mapOf(
    'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ё' to "yo",
    'ж' to "zh", 'з' to "z", 'и' to "i", 'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m",
    'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u",
    'ф' to "f", 'х' to "kh", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh", 'щ' to "shch",
    'ъ' to "", 'ы' to "y", 'ь' to "", 'э' to "e", 'ю' to "yu", 'я' to "ya"
)

internal fun transliterateSlug(raw: String): String {
    val sb = StringBuilder()
    for (ch in raw.trim().lowercase()) {
        val mapped = cyrillicTranslitMap[ch]
        if (mapped != null) {
            sb.append(mapped)
        } else {
            sb.append(ch)
        }
    }
    return sb.toString()
        .replace(Regex("[^a-z0-9~-]+"), "-")
        .replace(Regex("-{2,}"), "-")
        .trim('-')
        .take(64)
}

internal fun projectSlug(workspaceSlug: String, key: String) = "$workspaceSlug~${key.lowercase()}"

internal fun availableProjectSlug(base: String, used: Set<String>): String =
    if (base !in used) base else generateSequence(2) { it + 1 }.map { "$base-$it" }.first { it !in used }

data class UiHistoryEntry(
    val id: String,
    val actorId: String,
    val timestamp: String,
    val source: String,
    val field: String,
    val fieldLabel: String,
    val oldValue: String? = null,
    val newValue: String? = null,
    val relatedIssueId: String? = null
)

data class UiChecklistItem(
    val id: String,
    val text: String,
    var done: Boolean = false
)

data class UiChecklist(
    val id: String,
    val title: String,
    val items: MutableList<UiChecklistItem> = mutableListOf()
)

data class UiComment(
    val id: String,
    val authorId: String,
    val text: String,
    val createdAt: String,
    val replyToId: String? = null
)

data class UiIssueLink(
    val id: String,
    val linkTypeId: String,
    val sourceIssueId: String,
    val targetIssueId: String,
    val createdById: String,
    val createdAt: String
)

data class UiIssue(
    val id: String,
    val key: String,
    val projectId: String,
    val workspaceId: String,
    var title: String,
    var description: String,
    var typeId: String,
    var statusId: String,
    var priorityId: String,
    var requesterId: String,
    val authorId: String,
    var assigneeId: String? = null,
    var dueDate: String? = null,
    val tags: MutableList<String> = mutableListOf(),
    val customFields: MutableMap<String, Any?> = mutableMapOf(),
    var parentId: String? = null,
    val checklists: MutableList<UiChecklist> = mutableListOf(),
    val comments: MutableList<UiComment> = mutableListOf(),
    val history: MutableList<UiHistoryEntry> = mutableListOf(),
    var archived: Boolean = false,
    var cardColor: String? = null,
    val createdAt: String,
    var updatedAt: String
)

data class UiBoardCondition(
    val field: String,
    val operator: String, // eq, neq, in
    val value: Any?
)

data class UiBoardDropAction(
    val field: String,
    val value: Any?
)

data class UiBoardColumn(
    val id: String,
    val title: String,
    val value: Any? = null,
    val isEmptyColumn: Boolean = false,
    val matchMode: String = "all", // all (AND), any (OR)
    val conditions: List<UiBoardCondition> = emptyList(),
    val dropActions: List<UiBoardDropAction> = emptyList()
)

data class UiBoard(
    val id: String,
    val projectId: String,
    var name: String,
    var groupBy: String, // status, assignee, priority, type, tags, custom_field, custom_rules
    var groupFieldId: String? = null,
    val columns: MutableList<UiBoardColumn>,
    var sortBy: String = "manual",
    val visibleFields: MutableList<String> = mutableListOf("priority", "type", "assignee", "dueDate", "cf-component"),
    val manualOrder: MutableMap<String, MutableList<String>> = mutableMapOf(),
    var filterMatchMode: String = "all", // all (AND), any (OR)
    val filterConditions: MutableList<UiBoardCondition> = mutableListOf(),
    var groupRegexSource: String? = null, // title, description, key, tags
    var groupRegexPattern: String? = null,
    var groupRegexIndex: Int = 1,
    var sortOrder: Int = 0
)

data class UiCanvasNode(
    val id: String,
    val kind: String, // sticky, section, task
    var x: Int,
    var y: Int,
    var width: Int? = null,
    var height: Int? = null,
    var text: String? = null,
    var title: String? = null,
    var linkedIssueId: String? = null,
    var displayAsCard: Boolean = false,
    var issueId: String? = null,
    var version: Int = 1
)

data class UiCanvasEdge(
    val id: String,
    val source: String,
    val target: String,
    var label: String,
    var linkedTrackerLinkId: String? = null
)

data class UiCanvas(
    val id: String,
    val projectId: String,
    var name: String,
    val nodes: MutableList<UiCanvasNode>,
    val edges: MutableList<UiCanvasEdge>,
    var sortOrder: Int = 0
)

internal fun UiIssue.withVisibleHistory(canReadIssue: (String) -> Boolean): UiIssue =
    copy(history = history.filterTo(mutableListOf()) { entry ->
        entry.relatedIssueId?.let(canReadIssue) ?: true
    })

internal fun UiCanvas.withVisibleTasks(canReadIssue: (String) -> Boolean): UiCanvas {
    val restrictedNodes = nodes.filter { node ->
        listOfNotNull(node.issueId, node.linkedIssueId).any { !canReadIssue(it) }
    }.mapTo(mutableSetOf(), UiCanvasNode::id)
    if (restrictedNodes.isEmpty()) return this
    return copy(
        nodes = nodes.mapTo(mutableListOf()) { node ->
            if (node.id in restrictedNodes) {
                node.copy(kind = "restricted", text = null, title = null, issueId = null, linkedIssueId = null, displayAsCard = false)
            } else node
        },
        edges = edges.mapTo(mutableListOf()) { edge ->
            if (edge.source in restrictedNodes || edge.target in restrictedNodes) {
                edge.copy(label = "", linkedTrackerLinkId = null)
            } else edge
        }
    )
}

data class UiNotification(
    val id: String,
    val recipientId: String,
    val type: String, // assigned, mentioned, reply
    val issueId: String,
    val actorId: String,
    val preview: String,
    var read: Boolean = false,
    val createdAt: String
)

data class UiNotificationView(
    val id: String,
    val type: String,
    val accessible: Boolean,
    val issueKey: String?,
    val issueTitle: String,
    val preview: String,
    val actorName: String?,
    val read: Boolean,
    val createdAt: String,
    val issueId: String? = null
)

data class UiToken(
    val id: String,
    val name: String,
    val channel: String, // REST API, MCP
    val profile: String, // read_only, scoped_workspace, admin
    val subjectUserId: String,
    val workspaceIds: List<String>,
    val operations: List<String>,
    val audience: String,
    val createdAt: String,
    val expiresAt: String,
    var revoked: Boolean = false,
    @field:Schema(description = "Значение токена доступно его владельцу.")
    val tokenValue: String = "",
    val projectIds: List<String>? = null
)

data class UiInvitation(
    val id: String,
    val workspaceId: String,
    val email: String,
    val role: String,
    val token: String,
    var status: String, // pending, accepted, revoked
    val invitedById: String,
    val expiresAt: String,
    val createdAt: String
)

data class UiInvitationDetails(
    val id: String,
    val workspaceId: String,
    val workspaceName: String,
    val email: String,
    val role: String,
    val status: String,
    val invitedByName: String,
    val expiresAt: String,
    val createdAt: String,
    val expired: Boolean,
    val emailMatches: Boolean,
    val currentUserEmail: String
)

data class UiMissingField(
    val id: String,
    val label: String,
    val kind: String, // system, custom
    val inputType: String, // select, text
    val options: List<Map<String, String>> = emptyList()
)

data class UiActionResult<T>(
    val ok: Boolean,
    val data: T? = null,
    val error: String? = null,
    val missingFields: List<UiMissingField> = emptyList(),
    val replayed: Boolean = false,
    val warning: String? = null
)

data class UiCardMove(val issueId: String, val fromColId: String)

data class UiCardMoveOutcome(
    val issueId: String,
    val moved: Boolean = false,
    val error: String? = null,
    val missingFields: List<UiMissingField> = emptyList()
)

data class UiBulkMoveResult(val outcomes: List<UiCardMoveOutcome>)

data class UiBulkActionOutcome(
    val issueId: String,
    val applied: Boolean = false,
    val error: String? = null,
    val missingFields: List<UiMissingField> = emptyList()
)

data class UiBulkActionResult(
    val action: String,
    val updatedCount: Int,
    val outcomes: List<UiBulkActionOutcome>
)
