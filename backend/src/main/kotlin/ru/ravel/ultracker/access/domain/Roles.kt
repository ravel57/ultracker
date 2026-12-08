package ru.ravel.ultracker.access.domain

enum class WorkspaceRole {
    WORKSPACE_OWNER,
    WORKSPACE_ADMIN,
    MEMBER,
    VIEWER
}

enum class ProjectRole {
    PROJECT_ADMIN,
    MEMBER,
    VIEWER
}

enum class InvitationStatus {
    PENDING,
    ACCEPTED,
    REVOKED
}
