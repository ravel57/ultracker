package ru.ravel.ultracker.web

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.JpaSpecificationExecutor
import java.util.UUID

@Entity
@Table(name = "issues")
class IssueEntity(
    @Id
    @Column(length = 64)
    val id: String,

    @Column(name = "issue_key", nullable = false, length = 32)
    var issueKey: String,

    @Column(name = "project_id", nullable = false)
    var projectId: UUID,

    @Column(name = "workspace_id", nullable = false)
    var workspaceId: UUID,

    @Column(nullable = false, length = 500)
    var title: String,

    @Column(nullable = false, columnDefinition = "TEXT")
    var description: String = "",

    @Column(name = "type_id", nullable = false, length = 64)
    var typeId: String,

    @Column(name = "status_id", nullable = false, length = 64)
    var statusId: String,

    @Column(name = "priority_id", nullable = false, length = 64)
    var priorityId: String,

    @Column(name = "requester_id", nullable = false, length = 64)
    var requesterId: String,

    @Column(name = "author_id", nullable = false, length = 64)
    var authorId: String,

    @Column(name = "assignee_id", length = 64)
    var assigneeId: String? = null,

    @Column(name = "due_date", length = 32)
    var dueDate: String? = null,

    @Column(name = "parent_id", length = 64)
    var parentId: String? = null,

    @Column(nullable = false)
    var archived: Boolean = false,

    @Column(name = "payload_json", nullable = false, columnDefinition = "TEXT")
    var payloadJson: String = "{}",

    @Column(name = "search_tags", nullable = false, columnDefinition = "TEXT")
    var searchTags: String = "",

    @Column(name = "created_at", nullable = false, length = 64)
    var createdAt: String,

    @Column(name = "updated_at", nullable = false, length = 64)
    var updatedAt: String
)

@Entity
@Table(name = "issue_links")
class IssueLinkEntity(
    @Id
    @Column(length = 64)
    val id: String,

    @Column(name = "link_type_id", nullable = false, length = 64)
    var linkTypeId: String,

    @Column(name = "source_issue_id", nullable = false, length = 64)
    var sourceIssueId: String,

    @Column(name = "target_issue_id", nullable = false, length = 64)
    var targetIssueId: String,

    @Column(name = "created_by_id", nullable = false, length = 64)
    var createdById: String,

    @Column(name = "created_at", nullable = false, length = 64)
    var createdAt: String
)

@Entity
@Table(name = "boards")
class BoardEntity(
    @Id
    @Column(length = 64)
    val id: String,

    @Column(name = "project_id", nullable = false)
    var projectId: UUID,

    @Column(nullable = false, length = 160)
    var name: String,

    @Column(name = "group_by", nullable = false, length = 64)
    var groupBy: String,

    @Column(name = "group_field_id", length = 64)
    var groupFieldId: String? = null,

    @Column(name = "sort_by", nullable = false, length = 64)
    var sortBy: String = "manual",

    @Column(name = "payload_json", nullable = false, columnDefinition = "TEXT")
    var payloadJson: String = "{}"
)

@Entity
@Table(name = "canvases")
class CanvasEntity(
    @Id
    @Column(length = 64)
    val id: String,

    @Column(name = "project_id", nullable = false)
    var projectId: UUID,

    @Column(nullable = false, length = 160)
    var name: String,

    @Column(name = "payload_json", nullable = false, columnDefinition = "TEXT")
    var payloadJson: String = "{}"
)

@Entity
@Table(name = "notifications")
class NotificationEntity(
    @Id
    @Column(length = 64)
    val id: String,

    @Column(name = "recipient_id", nullable = false)
    var recipientId: UUID,

    @Column(nullable = false, length = 32)
    var type: String,

    @Column(name = "issue_id", nullable = false, length = 64)
    var issueId: String,

    @Column(name = "actor_id", nullable = false, length = 64)
    var actorId: String,

    @Column(nullable = false, columnDefinition = "TEXT")
    var preview: String = "",

    @Column(name = "is_read", nullable = false)
    var isRead: Boolean = false,

    @Column(name = "created_at", nullable = false, length = 64)
    var createdAt: String
)

@Entity
@Table(name = "api_tokens")
class ApiTokenEntity(
    @Id
    @Column(length = 64)
    val id: String,

    @Column(nullable = false, length = 160)
    var name: String,

    @Column(nullable = false, length = 32)
    var channel: String,

    @Column(nullable = false, length = 64)
    var profile: String,

    @Column(name = "subject_user_id", nullable = false)
    var subjectUserId: UUID,

    @Column(nullable = false, length = 255)
    var audience: String,

    @Column(nullable = false)
    var revoked: Boolean = false,

    @Column(name = "token_value", nullable = false, columnDefinition = "TEXT")
    var tokenValue: String = "",

    @Column(name = "payload_json", nullable = false, columnDefinition = "TEXT")
    var payloadJson: String = "{}",

    @Column(name = "created_at", nullable = false, length = 64)
    var createdAt: String,

    @Column(name = "expires_at", nullable = false, length = 64)
    var expiresAt: String
)

interface IssueEntityRepository : JpaRepository<IssueEntity, String>, JpaSpecificationExecutor<IssueEntity>
interface IssueLinkEntityRepository : JpaRepository<IssueLinkEntity, String>
interface BoardEntityRepository : JpaRepository<BoardEntity, String>
interface CanvasEntityRepository : JpaRepository<CanvasEntity, String>
interface NotificationEntityRepository : JpaRepository<NotificationEntity, String>
interface ApiTokenEntityRepository : JpaRepository<ApiTokenEntity, String>
