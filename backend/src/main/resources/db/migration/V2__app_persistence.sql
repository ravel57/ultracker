ALTER TABLE users ADD COLUMN password_hash VARCHAR(255) NOT NULL DEFAULT '';
ALTER TABLE users ADD COLUMN initials VARCHAR(16) NOT NULL DEFAULT '';
ALTER TABLE users ADD COLUMN enabled BOOLEAN NOT NULL DEFAULT TRUE;

ALTER TABLE workspaces ADD COLUMN templates_json TEXT NOT NULL DEFAULT '{}';
ALTER TABLE projects ADD COLUMN config_json TEXT NOT NULL DEFAULT '{}';

CREATE TABLE issues (
    id VARCHAR(64) PRIMARY KEY,
    issue_key VARCHAR(32) NOT NULL,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    workspace_id UUID NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
    title VARCHAR(500) NOT NULL,
    description TEXT NOT NULL DEFAULT '',
    type_id VARCHAR(64) NOT NULL,
    status_id VARCHAR(64) NOT NULL,
    priority_id VARCHAR(64) NOT NULL,
    requester_id VARCHAR(64) NOT NULL,
    author_id VARCHAR(64) NOT NULL,
    assignee_id VARCHAR(64),
    due_date VARCHAR(32),
    parent_id VARCHAR(64),
    archived BOOLEAN NOT NULL DEFAULT FALSE,
    payload_json TEXT NOT NULL DEFAULT '{}',
    created_at VARCHAR(64) NOT NULL,
    updated_at VARCHAR(64) NOT NULL
);

CREATE INDEX idx_issues_project ON issues(project_id);
CREATE INDEX idx_issues_key ON issues(issue_key);

CREATE TABLE issue_links (
    id VARCHAR(64) PRIMARY KEY,
    link_type_id VARCHAR(64) NOT NULL,
    source_issue_id VARCHAR(64) NOT NULL REFERENCES issues(id) ON DELETE CASCADE,
    target_issue_id VARCHAR(64) NOT NULL REFERENCES issues(id) ON DELETE CASCADE,
    created_by_id VARCHAR(64) NOT NULL,
    created_at VARCHAR(64) NOT NULL
);

CREATE TABLE boards (
    id VARCHAR(64) PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    name VARCHAR(160) NOT NULL,
    group_by VARCHAR(64) NOT NULL,
    group_field_id VARCHAR(64),
    sort_by VARCHAR(64) NOT NULL DEFAULT 'manual',
    payload_json TEXT NOT NULL DEFAULT '{}'
);

CREATE INDEX idx_boards_project ON boards(project_id);

CREATE TABLE canvases (
    id VARCHAR(64) PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    name VARCHAR(160) NOT NULL,
    payload_json TEXT NOT NULL DEFAULT '{}'
);

CREATE INDEX idx_canvases_project ON canvases(project_id);

CREATE TABLE notifications (
    id VARCHAR(64) PRIMARY KEY,
    recipient_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    type VARCHAR(32) NOT NULL,
    issue_id VARCHAR(64) NOT NULL,
    actor_id VARCHAR(64) NOT NULL,
    preview TEXT NOT NULL DEFAULT '',
    is_read BOOLEAN NOT NULL DEFAULT FALSE,
    created_at VARCHAR(64) NOT NULL
);

CREATE INDEX idx_notifications_recipient ON notifications(recipient_id);

CREATE TABLE api_tokens (
    id VARCHAR(64) PRIMARY KEY,
    name VARCHAR(160) NOT NULL,
    channel VARCHAR(32) NOT NULL,
    profile VARCHAR(64) NOT NULL,
    subject_user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    audience VARCHAR(255) NOT NULL,
    revoked BOOLEAN NOT NULL DEFAULT FALSE,
    token_value TEXT NOT NULL DEFAULT '',
    payload_json TEXT NOT NULL DEFAULT '{}',
    created_at VARCHAR(64) NOT NULL,
    expires_at VARCHAR(64) NOT NULL
);
