CREATE TABLE integration_audit_events (
    id UUID PRIMARY KEY,
    actor_id UUID NOT NULL,
    channel VARCHAR(16) NOT NULL,
    integration_id VARCHAR(64) NOT NULL,
    action VARCHAR(64) NOT NULL,
    target_type VARCHAR(32) NOT NULL,
    target_id VARCHAR(128) NOT NULL,
    occurred_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX integration_audit_target_idx ON integration_audit_events (target_type, target_id, occurred_at);
