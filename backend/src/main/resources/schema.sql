CREATE TABLE IF NOT EXISTS aps_plan (
    id BIGSERIAL PRIMARY KEY,
    base_id BIGINT REFERENCES aps_plan(id),
    revision BIGINT NOT NULL CHECK (revision >= 0),
    status VARCHAR(16) NOT NULL CHECK (status IN ('DRAFT', 'PUBLISHED', 'ARCHIVED')),
    input_json JSONB NOT NULL,
    result_json JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE UNIQUE INDEX IF NOT EXISTS aps_one_published ON aps_plan (status) WHERE status = 'PUBLISHED';
CREATE TABLE IF NOT EXISTS aps_workspace (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    revision BIGINT NOT NULL DEFAULT 0,
    input_json JSONB NOT NULL,
    published_id BIGINT REFERENCES aps_plan(id)
);
