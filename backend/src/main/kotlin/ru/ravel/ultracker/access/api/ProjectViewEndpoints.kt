package ru.ravel.ultracker.access.api

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.*
import ru.ravel.ultracker.access.security.AuthenticatedPrincipal
import ru.ravel.ultracker.access.security.CurrentUserService
import ru.ravel.ultracker.access.service.AccessService
import ru.ravel.ultracker.common.BadRequestException
import ru.ravel.ultracker.common.NotFoundException
import ru.ravel.ultracker.web.*
import java.util.UUID

internal const val PROJECT_SETTINGS_PATH = "/api/v1/projects/{projectId}/settings"
internal const val PROJECT_DEFAULTS_PATH = "/api/v1/projects/{projectId}/settings/defaults"
internal const val PROJECT_BOARDS_PATH = "/api/v1/projects/{projectId}/boards"
internal const val PROJECT_BOARD_PATH = "/api/v1/projects/{projectId}/boards/{id}"
internal const val PROJECT_BOARD_MOVE_PATH = "/api/v1/projects/{projectId}/boards/{id}/move"
internal const val PROJECT_CANVASES_PATH = "/api/v1/projects/{projectId}/canvases"
internal const val PROJECT_CANVAS_PATH = "/api/v1/projects/{projectId}/canvases/{id}"
internal const val PROJECT_FIELDS_PATH = "/api/v1/projects/{projectId}/fields"
internal const val PROJECT_FIELD_PATH = "/api/v1/projects/{projectId}/fields/{id}"

data class PublicPage<T>(val items: List<T>, val page: Int, val size: Int, val totalElements: Int)
data class PublicBoardMove(val issueId: String, val fromColId: String, val toColId: String, val extraFields: Map<String, Any?> = emptyMap())
data class PublicFieldSettings(
    val name: String? = null,
    val type: String? = null,
    val description: String? = null,
    val required: Boolean? = null,
    val optionsRaw: String? = null,
    val applicableTypeIds: List<String>? = null,
    val defaultValue: Any? = null,
    val clearDefault: Boolean = false,
    val sourceField: String? = null,
    val pattern: String? = null,
    val groupIndex: Int? = null,
    val fallbackValue: String? = null
)

@RestController
@Tag(name = "Public Project Views v1")
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "400", description = "Неверные данные или нарушение правил проекта")
@ApiResponse(responseCode = "401", description = "Токен отсутствует, недействителен или не имеет разрешения")
@ApiResponse(responseCode = "403", description = "У пользователя нет требуемой роли")
@ApiResponse(responseCode = "404", description = "Объект не найден в доступном проекте")
class ProjectViewEndpoints(
    private val currentUser: CurrentUserService,
    private val access: AccessService,
    private val store: UiWorkspaceStore
) {
    @Operation(summary = "Получить справочники и рабочие процессы проекта")
    @GetMapping(PROJECT_SETTINGS_PATH)
    fun settings(@PathVariable projectId: UUID): UiProject = use(projectId) {
        store.getProject(projectId.toString()) ?: throw NotFoundException("Проект не найден.")
    }

    @Operation(summary = "Настроить тип и приоритет новых задач по умолчанию")
    @PatchMapping(PROJECT_DEFAULTS_PATH)
    fun defaults(@PathVariable projectId: UUID, @RequestBody body: AppUiApiController.IssueDefaultsBody): UiProject =
        use(projectId, admin = true) { principal ->
            store.updateIssueDefaults(principal.actorId, projectId.toString(), body.typeId, body.priorityId).value()
        }

    @Operation(summary = "Получить страницу досок проекта")
    @GetMapping(PROJECT_BOARDS_PATH)
    fun boards(@PathVariable projectId: UUID, @RequestParam(defaultValue = "0") page: Int, @RequestParam(defaultValue = "50") size: Int): PublicPage<UiBoard> =
        use(projectId) { paginate(store.projectBoards(projectId.toString()).sortedBy { it.sortOrder }, page, size) }

    @Operation(summary = "Получить доску")
    @GetMapping(PROJECT_BOARD_PATH)
    fun board(@PathVariable projectId: UUID, @PathVariable id: String): UiBoard =
        use(projectId) { requireBoard(projectId, id) }

    @Operation(summary = "Создать доску проекта")
    @PostMapping(PROJECT_BOARDS_PATH)
    @ResponseStatus(HttpStatus.CREATED)
    fun addBoard(@PathVariable projectId: UUID, @RequestBody body: AppUiApiController.CreateBoardBody): UiBoard =
        use(projectId, admin = true) { principal ->
            store.createBoard(principal.actorId, projectId.toString(), body.name, body.groupBy, body.groupFieldId, body.columns,
                body.filterMatchMode, body.filterConditions, body.groupRegexSource, body.groupRegexPattern, body.groupRegexIndex).value()
        }

    @Operation(summary = "Изменить конфигурацию доски")
    @PatchMapping(PROJECT_BOARD_PATH)
    fun patchBoard(@PathVariable projectId: UUID, @PathVariable id: String, @RequestBody body: AppUiApiController.PatchBoardBody): UiBoard =
        use(projectId, admin = true) { principal ->
            requireBoard(projectId, id)
            store.updateBoard(principal.actorId, id, body.name, body.groupBy, body.groupFieldId, body.columns, body.sortBy, body.visibleFields,
                body.filterMatchMode, body.filterConditions, body.groupRegexSource, body.groupRegexPattern, body.groupRegexIndex).value()
        }

    @Operation(summary = "Удалить доску")
    @DeleteMapping(PROJECT_BOARD_PATH)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun deleteBoard(@PathVariable projectId: UUID, @PathVariable id: String) {
        use(projectId, admin = true) { principal ->
            requireBoard(projectId, id)
            store.deleteBoard(principal.actorId, id).checkSuccess()
        }
    }

    @Operation(summary = "Переместить задачу между колонками")
    @PostMapping(PROJECT_BOARD_MOVE_PATH)
    fun move(@PathVariable projectId: UUID, @PathVariable id: String, @RequestBody body: PublicBoardMove): UiIssue =
        use(projectId, write = true) { principal ->
            requireBoard(projectId, id)
            store.moveCard(principal.actorId, "REST API", id, body.issueId, body.fromColId, body.toColId, body.extraFields).value()
                .withVisibleHistory { canReadIssue(principal, it) }
        }

    @Operation(summary = "Получить страницу холстов проекта")
    @GetMapping(PROJECT_CANVASES_PATH)
    fun canvases(@PathVariable projectId: UUID, @RequestParam(defaultValue = "0") page: Int, @RequestParam(defaultValue = "50") size: Int): PublicPage<UiCanvas> =
        use(projectId) { principal ->
            val found = paginate(store.projectCanvases(projectId.toString()).sortedBy { it.sortOrder }, page, size)
            found.copy(items = found.items.map { it.withVisibleTasks { issueId -> canReadIssue(principal, issueId) } })
        }

    @Operation(summary = "Получить холст с видимыми задачами")
    @GetMapping(PROJECT_CANVAS_PATH)
    fun canvas(@PathVariable projectId: UUID, @PathVariable id: String): UiCanvas =
        use(projectId) { principal -> requireCanvas(projectId, id).withVisibleTasks { canReadIssue(principal, it) } }

    @Operation(summary = "Создать холст проекта")
    @ResponseStatus(HttpStatus.CREATED)
    @PostMapping(PROJECT_CANVASES_PATH)
    fun createCanvas(@PathVariable projectId: UUID, @RequestBody body: UiNameRequest): UiCanvas =
        use(projectId, write = true) { principal -> store.createCanvas(principal.actorId, projectId.toString(), body.name).value() }

    @Operation(summary = "Переименовать холст")
    @PatchMapping(PROJECT_CANVAS_PATH)
    fun renameCanvas(@PathVariable projectId: UUID, @PathVariable id: String, @RequestBody body: UiNameRequest): UiCanvas =
        use(projectId, write = true) { principal ->
            requireCanvas(projectId, id)
            store.renameCanvas(principal.actorId, id, body.name).value().withVisibleTasks { canReadIssue(principal, it) }
        }

    @Operation(summary = "Удалить холст")
    @DeleteMapping(PROJECT_CANVAS_PATH)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun removeCanvas(@PathVariable projectId: UUID, @PathVariable id: String) {
        use(projectId, write = true) { principal ->
            requireCanvas(projectId, id)
            store.deleteCanvas(principal.actorId, id).checkSuccess()
        }
    }

    @Operation(summary = "Получить страницу пользовательских полей проекта")
    @GetMapping(PROJECT_FIELDS_PATH)
    fun fields(@PathVariable projectId: UUID, @RequestParam(defaultValue = "0") page: Int, @RequestParam(defaultValue = "50") size: Int): PublicPage<UiCustomField> =
        use(projectId) { paginate(store.getProject(projectId.toString())?.customFields.orEmpty(), page, size) }

    @Operation(summary = "Добавить пользовательское поле")
    @ResponseStatus(HttpStatus.CREATED)
    @PostMapping(PROJECT_FIELDS_PATH)
    fun createField(@PathVariable projectId: UUID, @RequestBody body: PublicFieldSettings): UiCustomField =
        use(projectId, admin = true) { principal ->
            store.addCustomField(principal.actorId, projectId.toString(), body.name.orEmpty(), body.type.orEmpty(),
                body.description.orEmpty(), body.required == true, body.optionsRaw.orEmpty(), body.sourceField, body.pattern,
                body.groupIndex ?: 1, body.fallbackValue, body.applicableTypeIds.orEmpty(), body.defaultValue).value()
        }

    @Operation(summary = "Изменить пользовательское поле")
    @PatchMapping(PROJECT_FIELD_PATH)
    fun patchField(@PathVariable projectId: UUID, @PathVariable id: String, @RequestBody body: PublicFieldSettings): UiCustomField =
        use(projectId, admin = true) { principal ->
            store.updateCustomField(principal.actorId, projectId.toString(), id, body.name, body.description, body.required,
                body.optionsRaw, body.sourceField, body.pattern, body.groupIndex, body.fallbackValue, body.applicableTypeIds,
                if (body.clearDefault) null else body.defaultValue, body.clearDefault || body.defaultValue != null).value()
        }

    private fun requireBoard(projectId: UUID, id: String): UiBoard =
        store.projectBoards(projectId.toString()).find { it.id == id } ?: throw NotFoundException("Доска не найдена.")

    private fun requireCanvas(projectId: UUID, id: String): UiCanvas =
        store.projectCanvases(projectId.toString()).find { it.id == id } ?: throw NotFoundException("Холст не найден.")

    private fun canReadIssue(principal: AuthenticatedPrincipal, id: String): Boolean {
        val issue = store.getIssueById(id) ?: return false
        return try { access.requireProjectRead(principal, UUID.fromString(issue.projectId)); true }
        catch (_: NotFoundException) { false }
    }

    private fun <T> use(projectId: UUID, admin: Boolean = false, write: Boolean = false, action: (AuthenticatedPrincipal) -> T): T =
        synchronized(store) {
            val principal = currentUser.requireCurrentPrincipal()
            when {
                admin -> access.requireProjectAdmin(principal, projectId)
                write -> access.requireProjectWrite(principal, projectId)
                else -> access.requireProjectRead(principal, projectId)
            }
            action(principal)
        }

    private val AuthenticatedPrincipal.actorId: String get() = user.id.toString()

    private fun UiActionResult<*>.checkSuccess() {
        if (!ok) throw BadRequestException(error ?: "Операция отклонена.")
    }

    private fun <T : Any> UiActionResult<T>.value(): T {
        checkSuccess()
        return checkNotNull(data)
    }

    private fun <T> paginate(rows: List<T>, page: Int, size: Int): PublicPage<T> {
        if (page < 0 || size !in 1..100) throw BadRequestException("Допустимы page ≥ 0 и size от 1 до 100.")
        val start = (page.toLong() * size).coerceAtMost(rows.size.toLong()).toInt()
        return PublicPage(rows.subList(start, start + minOf(size, rows.size - start)), page, size, rows.size)
    }
}
