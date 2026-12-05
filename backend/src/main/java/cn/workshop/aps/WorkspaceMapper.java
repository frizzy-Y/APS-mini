package cn.workshop.aps;

import org.apache.ibatis.annotations.*;

@Mapper
public interface WorkspaceMapper {
    record Row(long revision, String inputJson, Long publishedId) {}
    record Head(long revision, Long publishedId) {}

    @Insert("""
            INSERT INTO aps_workspace(id, input_json, catalog_migrated)
            VALUES (1, aps_workspace_metadata(CAST(#{json} AS jsonb)), true)
            ON CONFLICT(id) DO NOTHING
            """)
    int initialize(@Param("json") String json);

    // Read the header and its complete catalog at one PostgreSQL MVCC snapshot.
    // Positions preserve both routing order and the solver's tie-break for split quantities.
    @Select("""
            WITH resources AS (
                SELECT 'product' AS owner_type, product_id AS owner_id, step_id, resource_id, share, position
                FROM aps_product_step_resource
                UNION ALL
                SELECT 'order', order_id, step_id, resource_id, share, position
                FROM aps_order_step_resource
            ), resource_lists AS (
                SELECT owner_type, owner_id, step_id, jsonb_agg(
                    jsonb_build_object('id', resource_id, 'share', share) ORDER BY position
                ) AS items
                FROM resources GROUP BY owner_type, owner_id, step_id
            ), steps AS (
                SELECT 'product' AS owner_type, product_id AS owner_id, id, name, capability, type, share, position
                FROM aps_product_step
                UNION ALL
                SELECT 'order', order_id, id, name, capability, type, share, position
                FROM aps_order_step
            ), routes AS (
                SELECT s.owner_type, s.owner_id, jsonb_agg(jsonb_build_object(
                    'id', s.id, 'name', s.name, 'capability', s.capability, 'type', s.type,
                    'share', s.share, 'resources', COALESCE(r.items, '[]'::jsonb)
                ) ORDER BY s.position) AS items
                FROM steps s LEFT JOIN resource_lists r
                  ON r.owner_type = s.owner_type AND r.owner_id = s.owner_id AND r.step_id = s.id
                GROUP BY s.owner_type, s.owner_id
            ), agreed AS (
                SELECT order_id, jsonb_object_agg(step_id, days) AS days
                FROM aps_order_agreed_day GROUP BY order_id
            ), machines AS (
                SELECT jsonb_agg(jsonb_build_object(
                    'id', id, 'name', name, 'capability', capability,
                    'dailyHours', daily_hours, 'active', active, 'type', type
                ) ORDER BY position) AS items FROM aps_machine
            ), products AS (
                SELECT jsonb_agg(jsonb_build_object(
                    'id', p.id, 'name', p.name, 'steps', COALESCE(r.items, '[]'::jsonb)
                ) ORDER BY p.position) AS items
                FROM aps_product p LEFT JOIN routes r ON r.owner_type = 'product' AND r.owner_id = p.id
            ), orders AS (
                SELECT jsonb_agg(jsonb_build_object(
                    'id', o.id, 'productId', o.product_id, 'quantity', o.quantity,
                    'totalHours', o.total_hours, 'dueDate', o.due_date, 'priority', o.priority,
                    'startDate', o.start_date, 'planQuantity', o.plan_quantity, 'included', o.included,
                    'steps', CASE WHEN o.has_steps THEN COALESCE(r.items, '[]'::jsonb) END,
                    'agreedDays', CASE WHEN o.has_agreed_days THEN COALESCE(a.days, '{}'::jsonb) END
                ) ORDER BY o.position) AS items
                FROM aps_work_order o LEFT JOIN routes r ON r.owner_type = 'order' AND r.owner_id = o.id
                LEFT JOIN agreed a ON a.order_id = o.id
            )
            SELECT w.revision, (w.input_json || jsonb_build_object(
                'machines', COALESCE(m.items, w.input_json->'machines', '[]'::jsonb),
                'products', COALESCE(p.items, w.input_json->'products', '[]'::jsonb),
                'orders',   COALESCE(o.items, w.input_json->'orders',   '[]'::jsonb)
            ))::text AS input_json, w.published_id
            FROM aps_workspace w CROSS JOIN machines m CROSS JOIN products p CROSS JOIN orders o
            WHERE w.id=1
            """)
    Row current();

    @Select("SELECT revision, published_id FROM aps_workspace WHERE id=1 FOR UPDATE")
    Head lock();

    @Delete("DELETE FROM aps_work_order")
    void clearOrders();

    @Delete("DELETE FROM aps_product")
    void clearProducts();

    @Delete("DELETE FROM aps_machine")
    void clearMachines();

    @Update("CALL aps_insert_catalog(CAST(#{input} AS jsonb))")
    void insertCatalog(@Param("input") String input);

    @Update("""
            UPDATE aps_workspace SET revision=revision+1,
                input_json=aps_workspace_metadata(CAST(#{input} AS jsonb)), published_id=#{publishedId}
            WHERE id=1
            """)
    int replace(@Param("input") String input, @Param("publishedId") Long publishedId);
}
