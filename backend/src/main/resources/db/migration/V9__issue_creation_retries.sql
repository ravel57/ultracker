CREATE TABLE issue_creation_retries (
    actor_id UUID NOT NULL,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    channel VARCHAR(16) NOT NULL,
    retry_key VARCHAR(200) NOT NULL,
    fingerprint VARCHAR(64) NOT NULL,
    issue_id VARCHAR(64) NOT NULL,
    PRIMARY KEY (actor_id, project_id, channel, retry_key)
);
