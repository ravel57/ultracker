CREATE TABLE issue_attachments (
    id VARCHAR(64) PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    issue_id VARCHAR(64) NOT NULL,
    filename VARCHAR(255) NOT NULL,
    content_type VARCHAR(100) NOT NULL,
    size_bytes BIGINT NOT NULL,
    data BYTEA NOT NULL,
    uploaded_by UUID NOT NULL,
    created_at VARCHAR(64) NOT NULL
);

CREATE INDEX idx_issue_attachments_project ON issue_attachments(project_id);
CREATE INDEX idx_issue_attachments_issue ON issue_attachments(issue_id);
