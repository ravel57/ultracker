CREATE TABLE project_custom_fields (
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    field_id VARCHAR(64) NOT NULL,
    field_type VARCHAR(32) NOT NULL,
    sort_position INTEGER NOT NULL,
    definition_json TEXT NOT NULL,
    PRIMARY KEY (project_id, field_id)
);

CREATE TABLE issue_custom_values (
    issue_id VARCHAR(64) NOT NULL REFERENCES issues(id) ON DELETE CASCADE,
    field_id VARCHAR(64) NOT NULL,
    value_json TEXT NOT NULL,
    text_value TEXT,
    number_value NUMERIC(1000, 100),
    boolean_value BOOLEAN,
    date_value DATE,
    PRIMARY KEY (issue_id, field_id)
);

CREATE TABLE issue_custom_value_options (
    issue_id VARCHAR(64) NOT NULL,
    field_id VARCHAR(64) NOT NULL,
    option_id VARCHAR(64) NOT NULL,
    PRIMARY KEY (issue_id, field_id, option_id),
    FOREIGN KEY (issue_id, field_id) REFERENCES issue_custom_values(issue_id, field_id) ON DELETE CASCADE
);

CREATE INDEX issue_custom_field_idx ON issue_custom_values (field_id);
CREATE INDEX issue_custom_number_idx ON issue_custom_values (field_id, number_value);
CREATE INDEX issue_custom_boolean_idx ON issue_custom_values (field_id, boolean_value);
CREATE INDEX issue_custom_date_idx ON issue_custom_values (field_id, date_value);
CREATE INDEX issue_custom_option_idx ON issue_custom_value_options (field_id, option_id);

ALTER TABLE issues ADD COLUMN search_tags TEXT NOT NULL DEFAULT '';
