package ru.ravel.ultracker.access.api

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import ru.ravel.ultracker.access.security.CurrentUserService
import ru.ravel.ultracker.access.service.IssueReadService
import ru.ravel.ultracker.common.NotFoundException
import ru.ravel.ultracker.web.UiChecklist
import ru.ravel.ultracker.web.UiWorkspaceStore

internal const val ISSUE_CHECKLIST_PATH = "/api/v1/issues/{issueId}/checklists"

data class ChecklistDraft(val id: String? = null, val title: String, val items: List<ChecklistItemDraft> = emptyList())
data class ChecklistItemDraft(val id: String? = null, val text: String, val done: Boolean = false)
data class ReplaceChecklistsRequest(val expectedUpdatedAt: String, val checklists: List<ChecklistDraft>)
data class IssueChecklists(val updatedAt: String, val checklists: List<UiChecklist>)

@SecurityRequirement(name = "bearerAuth")
@RestController
class IssueChecklistEndpoints(
    private val currentUser: CurrentUserService,
    private val issues: IssueReadService,
    private val store: UiWorkspaceStore
) {
    @Operation(summary = "Получить чек-листы задачи", tags = ["Public Issues v1"])
    @GetMapping(ISSUE_CHECKLIST_PATH)
    fun get(@PathVariable issueId: String): IssueChecklists = synchronized(store) {
        issues.get(currentUser.requireCurrentPrincipal(), issueId)
        val issue = store.getIssueById(issueId) ?: throw NotFoundException("Задача не найдена.")
        IssueChecklists(issue.updatedAt, issue.checklists)
    }

    @Operation(summary = "Сохранить чек-листы задачи", tags = ["Public Issues v1"])
    @PutMapping(ISSUE_CHECKLIST_PATH)
    fun save(@PathVariable issueId: String, @RequestBody body: ReplaceChecklistsRequest): IssueChecklists = synchronized(store) {
        val principal = currentUser.requireCurrentPrincipal()
        issues.requireWrite(principal, issueId)
        val issue = store.replaceChecklists(principal.user.id.toString(), issueId, body, "REST API", principal.integrationId ?: "OIDC")
        IssueChecklists(issue.updatedAt, issue.checklists)
    }
}
