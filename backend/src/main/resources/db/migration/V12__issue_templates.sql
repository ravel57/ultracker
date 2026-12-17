CREATE TABLE issue_templates (
    id VARCHAR(64) PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    name VARCHAR(160) NOT NULL,
    type_id VARCHAR(64),
    priority_id VARCHAR(64),
    title_template VARCHAR(500) NOT NULL DEFAULT '',
    description_template TEXT NOT NULL DEFAULT '',
    tags_json TEXT NOT NULL DEFAULT '[]',
    checklists_json TEXT NOT NULL DEFAULT '[]',
    created_at VARCHAR(64) NOT NULL
);

CREATE INDEX idx_issue_templates_project ON issue_templates(project_id);
