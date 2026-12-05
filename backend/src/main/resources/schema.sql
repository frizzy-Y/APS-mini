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

-- The current workspace is a singleton. Published and draft plan snapshots
-- intentionally retain their original JSON and do not reference these rows.
ALTER TABLE aps_workspace ADD COLUMN IF NOT EXISTS catalog_migrated BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE IF NOT EXISTS aps_machine (
    id TEXT PRIMARY KEY,
    name TEXT,
    capability TEXT NOT NULL,
    daily_hours NUMERIC NOT NULL CHECK (daily_hours BETWEEN 0 AND 24),
    active BOOLEAN NOT NULL,
    type TEXT,
    position INTEGER NOT NULL UNIQUE CHECK (position > 0)
);

CREATE TABLE IF NOT EXISTS aps_product (
    id TEXT PRIMARY KEY,
    name TEXT,
    position INTEGER NOT NULL UNIQUE CHECK (position > 0)
);

CREATE TABLE IF NOT EXISTS aps_product_step (
    product_id TEXT NOT NULL REFERENCES aps_product(id) ON DELETE CASCADE,
    id TEXT NOT NULL,
    name TEXT,
    capability TEXT NOT NULL,
    type TEXT NOT NULL CHECK (type IN ('INTERNAL','OUTSOURCE')),
    share NUMERIC NOT NULL CHECK (share > 0 AND share <= 100),
    position INTEGER NOT NULL CHECK (position > 0),
    PRIMARY KEY (product_id, id),
    UNIQUE (product_id, position),
    UNIQUE (product_id, id, type)
);

-- Resource identity is scoped by the operation type: an internal operation
-- references a machine, an outsourced one uses the supplier in workspace metadata.
CREATE TABLE IF NOT EXISTS aps_product_step_resource (
    product_id TEXT NOT NULL,
    step_id TEXT NOT NULL,
    resource_id TEXT NOT NULL,
    resource_type TEXT NOT NULL,
    machine_id TEXT GENERATED ALWAYS AS
        (CASE WHEN resource_type = 'INTERNAL' THEN resource_id END) STORED REFERENCES aps_machine(id),
    share NUMERIC NOT NULL CHECK (share BETWEEN 0 AND 100),
    position INTEGER NOT NULL CHECK (position > 0),
    PRIMARY KEY (product_id, step_id, resource_id),
    UNIQUE (product_id, step_id, position),
    FOREIGN KEY (product_id, step_id, resource_type)
        REFERENCES aps_product_step(product_id, id, type) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS aps_work_order (
    id TEXT PRIMARY KEY,
    product_id TEXT NOT NULL REFERENCES aps_product(id),
    quantity INTEGER NOT NULL CHECK (quantity > 0),
    total_hours NUMERIC NOT NULL CHECK (total_hours > 0),
    due_date DATE NOT NULL,
    priority TEXT NOT NULL CHECK (priority IN ('P1','P2','P3')),
    start_date DATE,
    plan_quantity INTEGER CHECK (plan_quantity BETWEEN 1 AND quantity),
    included BOOLEAN,
    has_steps BOOLEAN NOT NULL,
    has_agreed_days BOOLEAN NOT NULL,
    position INTEGER NOT NULL UNIQUE CHECK (position > 0)
);
CREATE INDEX IF NOT EXISTS aps_work_order_product_idx ON aps_work_order(product_id);

CREATE TABLE IF NOT EXISTS aps_order_step (
    order_id TEXT NOT NULL REFERENCES aps_work_order(id) ON DELETE CASCADE,
    id TEXT NOT NULL,
    name TEXT,
    capability TEXT NOT NULL,
    type TEXT NOT NULL CHECK (type IN ('INTERNAL','OUTSOURCE')),
    share NUMERIC NOT NULL CHECK (share > 0 AND share <= 100),
    position INTEGER NOT NULL CHECK (position > 0),
    PRIMARY KEY (order_id, id),
    UNIQUE (order_id, position),
    UNIQUE (order_id, id, type)
);

CREATE TABLE IF NOT EXISTS aps_order_step_resource (
    order_id TEXT NOT NULL,
    step_id TEXT NOT NULL,
    resource_id TEXT NOT NULL,
    resource_type TEXT NOT NULL,
    machine_id TEXT GENERATED ALWAYS AS
        (CASE WHEN resource_type = 'INTERNAL' THEN resource_id END) STORED REFERENCES aps_machine(id),
    share NUMERIC NOT NULL CHECK (share BETWEEN 0 AND 100),
    position INTEGER NOT NULL CHECK (position > 0),
    PRIMARY KEY (order_id, step_id, resource_id),
    UNIQUE (order_id, step_id, position),
    FOREIGN KEY (order_id, step_id, resource_type)
        REFERENCES aps_order_step(order_id, id, type) ON DELETE CASCADE
);

-- A negotiated lead time can refer to an inherited product step or an override.
CREATE TABLE IF NOT EXISTS aps_order_agreed_day (
    order_id TEXT NOT NULL REFERENCES aps_work_order(id) ON DELETE CASCADE,
    step_id TEXT NOT NULL,
    days INTEGER NOT NULL CHECK (days > 0),
    PRIMARY KEY (order_id, step_id)
);

-- Array content moves to rows. Keep explicit null markers for optional input
-- lists, including absent fields from old snapshots that deserialize as null.
CREATE OR REPLACE FUNCTION aps_workspace_metadata(payload JSONB) RETURNS JSONB
LANGUAGE SQL IMMUTABLE STRICT AS $metadata$
    SELECT (payload - ARRAY['machines','products','orders']) || COALESCE(
        (SELECT jsonb_object_agg(k, 'null'::jsonb)
         FROM unnest(ARRAY['machines','products','orders']) AS keys(k)
         WHERE NULLIF(payload->k, 'null'::jsonb) IS NULL),
        '{}'::jsonb
    )
$metadata$;

-- Both the Java save transaction and legacy migration use the same projection.
-- Ordinality preserves business order, including the tie-break for split pieces.
CREATE OR REPLACE PROCEDURE aps_insert_catalog(payload JSONB)
LANGUAGE SQL AS $insert_catalog$
    WITH machines AS (
        SELECT value AS data, ordinality AS pos
        FROM jsonb_array_elements(NULLIF(payload->'machines','null')) WITH ORDINALITY
    ), products AS (
        SELECT value AS data, ordinality AS pos
        FROM jsonb_array_elements(NULLIF(payload->'products','null')) WITH ORDINALITY
    ), orders AS (
        SELECT value AS data, ordinality AS pos
        FROM jsonb_array_elements(NULLIF(payload->'orders','null')) WITH ORDINALITY
    ), product_steps AS (
        SELECT p.data->>'id' AS product_id, s.value AS data, s.ordinality AS pos
        FROM products p
        CROSS JOIN LATERAL jsonb_array_elements(p.data->'steps') WITH ORDINALITY s
    ), order_steps AS (
        SELECT o.data->>'id' AS order_id, s.value AS data, s.ordinality AS pos
        FROM orders o
        CROSS JOIN LATERAL jsonb_array_elements(NULLIF(o.data->'steps','null')) WITH ORDINALITY s
    ), insert_machines AS (
        INSERT INTO aps_machine (id,name,capability,daily_hours,active,type,position)
        SELECT data->>'id', data->>'name', data->>'capability', (data->>'dailyHours')::numeric,
               (data->>'active')::boolean, data->>'type', pos
        FROM machines
    ), insert_products AS (
        INSERT INTO aps_product (id,name,position)
        SELECT data->>'id', data->>'name', pos FROM products
    ), insert_product_steps AS (
        INSERT INTO aps_product_step (product_id,id,name,capability,type,share,position)
        SELECT product_id, data->>'id', data->>'name', data->>'capability', data->>'type',
               (data->>'share')::numeric, pos FROM product_steps
    ), insert_product_resources AS (
        INSERT INTO aps_product_step_resource (product_id,step_id,resource_id,resource_type,share,position)
        SELECT s.product_id, s.data->>'id', r.value->>'id', s.data->>'type',
               (r.value->>'share')::numeric, r.ordinality
        FROM product_steps s CROSS JOIN LATERAL jsonb_array_elements(s.data->'resources') WITH ORDINALITY r
    ), insert_orders AS (
        INSERT INTO aps_work_order (id,product_id,quantity,total_hours,due_date,priority,
                                    start_date,plan_quantity,included,has_steps,has_agreed_days,position)
        SELECT data->>'id', data->>'productId', (data->>'quantity')::integer,
               (data->>'totalHours')::numeric, (data->>'dueDate')::date, data->>'priority',
               (data->>'startDate')::date, (data->>'planQuantity')::integer, (data->>'included')::boolean,
               NULLIF(data->'steps','null') IS NOT NULL, NULLIF(data->'agreedDays','null') IS NOT NULL, pos
        FROM orders
    ), insert_order_steps AS (
        INSERT INTO aps_order_step (order_id,id,name,capability,type,share,position)
        SELECT order_id, data->>'id', data->>'name', data->>'capability', data->>'type',
               (data->>'share')::numeric, pos FROM order_steps
    ), insert_order_resources AS (
        INSERT INTO aps_order_step_resource (order_id,step_id,resource_id,resource_type,share,position)
        SELECT s.order_id, s.data->>'id', r.value->>'id', s.data->>'type',
               (r.value->>'share')::numeric, r.ordinality
        FROM order_steps s CROSS JOIN LATERAL jsonb_array_elements(s.data->'resources') WITH ORDINALITY r
    )
    INSERT INTO aps_order_agreed_day (order_id,step_id,days)
    SELECT o.data->>'id', a.key, a.value::integer FROM orders o
    CROSS JOIN LATERAL jsonb_each_text(NULLIF(o.data->'agreedDays','null')) a
$insert_catalog$;

-- The single DO statement locks the old row, backfills and marks it migrated
-- atomically. A failed insert leaves the old payload, revision and plans intact.
-- A single-quoted body preserves its inner statement terminators in Spring's
-- SQL script reader, which does not treat dollar quotes as string literals.
DO '
DECLARE
    legacy JSONB;
BEGIN
    SELECT input_json INTO legacy
    FROM aps_workspace WHERE id = 1 AND NOT catalog_migrated FOR UPDATE;
    IF FOUND THEN
        CALL aps_insert_catalog(legacy);
        UPDATE aps_workspace
        SET input_json = aps_workspace_metadata(legacy), catalog_migrated = TRUE
        WHERE id = 1;
    END IF;
END';
