CREATE TABLE issue_tags (
    issue_id VARCHAR(64) NOT NULL REFERENCES issues(id) ON DELETE CASCADE,
    tag TEXT NOT NULL
);
CREATE INDEX issue_tags_issue_idx ON issue_tags (issue_id);
