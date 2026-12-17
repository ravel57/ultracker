CREATE TABLE saved_views (
    id VARCHAR(64) PRIMARY KEY,
    workspace_id UUID NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
    name VARCHAR(160) NOT NULL,
    filters_json TEXT NOT NULL DEFAULT '{}',
    created_by UUID NOT NULL,
    created_at VARCHAR(64) NOT NULL
);

CREATE INDEX idx_saved_views_workspace ON saved_views(workspace_id);
