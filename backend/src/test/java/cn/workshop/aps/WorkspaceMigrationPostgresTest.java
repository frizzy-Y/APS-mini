package cn.workshop.aps;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;

@EnabledIfEnvironmentVariable(named = "APS_TEST_DATABASE_URL", matches = ".+")
class WorkspaceMigrationPostgresTest {
    private final String schema = "aps_upgrade_" + UUID.randomUUID().toString().replace("-", "");
    private final String url = System.getenv("APS_TEST_DATABASE_URL");
    private final String user = System.getenv().getOrDefault("APS_TEST_DATABASE_USERNAME", "aps");
    private final String password = System.getenv().getOrDefault("APS_TEST_DATABASE_PASSWORD", "");
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules()
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    @Test
    void upgradesExistingWorkspaceAndKeepsPublishedSnapshotsAcrossRestart() throws Exception {
        ObjectNode original;
        try (var stream = new ClassPathResource("demo.json").getInputStream()) {
            original = (ObjectNode) json.readTree(stream);
        }
        PlanningInput historicalInput = json.treeToValue(original, PlanningInput.class);
        PlanningResult historicalResult = new DailySolver().solve(historicalInput);
        assertThat(historicalResult.issues()).isEmpty();
        ObjectNode legacy = legacyWorkspace(original);
        PlanningInput expected = json.treeToValue(legacy, PlanningInput.class);

        try (var admin = DriverManager.getConnection(url, user, password);
             var statement = admin.createStatement()) {
            statement.execute("CREATE SCHEMA " + schema);
            try {
                admin.setSchema(schema);
                long oldId = installPreviousRelease(admin, original, historicalResult, legacy);
                long newId;
                try (var app = start()) {
                    var service = app.getBean(PlanningService.class);
                    var jdbc = app.getBean(JdbcTemplate.class);
                    assertThat(jdbc.queryForObject("SELECT current_schema()", String.class)).isEqualTo(schema);
                    assertThat(service.workspace()).isEqualTo(new PlanningApi.Workspace(7, expected, oldId));
                    assertThat(service.plan(oldId).input()).isEqualTo(historicalInput);
                    assertThat(service.plan(oldId).result()).isEqualTo(historicalResult);
                    assertRelationalRows(jdbc, 2);

                    ObjectNode edit = legacy.deepCopy();
                    ((ObjectNode) edit.at("/orders/0")).put("totalHours", 4);
                    PlanningInput edited = json.treeToValue(edit, PlanningInput.class);
                    assertThat(service.save(new PlanningApi.Edit(7L, edited)).revision()).isEqualTo(8);
                    assertOrderHours(jdbc, 4);
                    ObjectNode candidate = edit.deepCopy();
                    ((ObjectNode) candidate.at("/orders/0")).put("totalHours", 6);
                    var draft = service.calculate(new PlanningApi.Edit(8L,
                            json.treeToValue(candidate, PlanningInput.class)));
                    assertThat(service.workspace().input()).isEqualTo(edited);
                    assertOrderHours(jdbc, 4);
                    assertThat(draft.result().tasks()).filteredOn(task -> task.stepId().equals("OP10"))
                            .extracting(PlanningResult.Task::resourceId).containsOnly("CK6150");
                    newId = service.publish(draft.id()).id();
                    assertThat(service.workspace()).isEqualTo(new PlanningApi.Workspace(9, draft.input(), newId));
                    assertThat(service.plan(oldId).status()).isEqualTo("ARCHIVED");
                    assertThat(service.plan(oldId).input()).isEqualTo(historicalInput);
                    assertThat(service.plan(oldId).result()).isEqualTo(historicalResult);
                    assertRelationalRows(jdbc, 6);
                    assertThat(jdbc.update("UPDATE aps_machine SET name=? WHERE id=?",
                            "试验台 CK6140", "CK6140")).isOne();
                    assertThat(service.workspace().input().machines().get(0).name()).isEqualTo("试验台 CK6140");
                    assertThat(service.plan(newId).input().machines().get(0).name())
                            .isEqualTo(historicalInput.machines().get(0).name());
                }
                try (var restarted = start()) {
                    var service = restarted.getBean(PlanningService.class);
                    var jdbc = restarted.getBean(JdbcTemplate.class);
                    assertThat(service.workspace().publishedId()).isEqualTo(newId);
                    assertThat(service.workspace().revision()).isEqualTo(9);
                    assertThat(service.workspace().input().machines().get(0).name()).isEqualTo("试验台 CK6140");
                    assertThat(service.list()).hasSize(2);
                    assertThat(service.plan(oldId).input()).isEqualTo(historicalInput);
                    assertRelationalRows(jdbc, 6);
                }
            } finally {
                statement.execute("DROP SCHEMA " + schema + " CASCADE");
            }
        }
    }

    private ObjectNode legacyWorkspace(ObjectNode original) {
        ObjectNode legacy = original.deepCopy();
        legacy.put("startDate", "2026-11-26").put("horizonDays", 90);
        ((ObjectNode) legacy.at("/calendar/exceptions")).put("2026-11-28", true);
        ObjectNode order = (ObjectNode) legacy.at("/orders/0");
        var steps = legacy.at("/products/0/steps").deepCopy();
        ((ObjectNode) steps.at("/0")).putArray("resources").addObject().put("id", "CK6150").put("share", 100);
        order.set("steps", steps);
        order.putObject("agreedDays");
        var later = legacy.withArray("orders").addObject();
        later.put("id", "DEFERRED").put("productId", "P-GEAR").put("quantity", 501)
                .put("totalHours", 200).put("dueDate", "2027-01-05").put("priority", "P3").put("included", false);
        later.putObject("agreedDays").put("OP30", 6);
        legacy.withArray("feedback").addObject().put("orderId", "WO-001").put("stepId", "OP10")
                .put("quantity", 2).put("asOfDate", "2026-11-25");
        var event = legacy.withArray("losses").addObject().put("machineId", "CK6140").put("date", "2026-11-26")
                .put("hours", 2).put("eventId", "legacy-event").put("reason", "主轴检修");
        legacy.withArray("losses").add(event.deepCopy());
        return legacy;
    }

    private long installPreviousRelease(Connection db, ObjectNode original, PlanningResult result,
                                        ObjectNode workspace) throws Exception {
        // Recreate the two tables used before the relational migration.
        try (var sql = db.createStatement()) {
            sql.execute("""
                    CREATE TABLE aps_plan (id BIGSERIAL PRIMARY KEY, base_id BIGINT REFERENCES aps_plan(id),
                        revision BIGINT NOT NULL, status VARCHAR(16) NOT NULL,
                        input_json JSONB NOT NULL, result_json JSONB NOT NULL,
                        created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP)
                    """);
            sql.execute("""
                    CREATE TABLE aps_workspace (id INTEGER PRIMARY KEY CHECK(id=1), revision BIGINT NOT NULL DEFAULT 0,
                        input_json JSONB NOT NULL, published_id BIGINT REFERENCES aps_plan(id))
                    """);
        }
        long id;
        try (var plan = db.prepareStatement("""
                INSERT INTO aps_plan(revision,status,input_json,result_json) VALUES (5,'PUBLISHED',?::jsonb,?::jsonb)
                RETURNING id
                """)) {
            plan.setString(1, original.toString());
            plan.setString(2, json.writeValueAsString(result));
            try (var keys = plan.executeQuery()) {
                keys.next();
                id = keys.getLong(1);
            }
        }
        try (var head = db.prepareStatement("""
                INSERT INTO aps_workspace(id,revision,input_json,published_id) VALUES (1,7,?::jsonb,?)
                """)) {
            head.setString(1, workspace.toString());
            head.setLong(2, id);
            head.executeUpdate();
        }
        return id;
    }

    private ConfigurableApplicationContext start() {
        Map<String, Object> settings = Map.of(
                "spring.datasource.url", url, "spring.datasource.username", user, "spring.datasource.password", password,
                "spring.datasource.hikari.schema", schema, "spring.datasource.hikari.maximum-pool-size", 2);
        return new SpringApplicationBuilder(ApsApplication.class).web(WebApplicationType.NONE)
                .initializers(ctx -> ctx.getEnvironment().getPropertySources()
                        .addFirst(new MapPropertySource("isolated-upgrade-database", settings)))
                .run();
    }

    private void assertRelationalRows(JdbcTemplate jdbc, int hours) {
        assertThat(jdbc.queryForObject("""
                SELECT catalog_migrated AND NOT jsonb_exists_any(input_json, ARRAY['machines','products','orders'])
                FROM aps_workspace WHERE id=1
                """, Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM aps_machine", Integer.class)).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM aps_product", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM aps_work_order", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForList("""
                SELECT resource_id FROM aps_product_step_resource
                WHERE product_id='P-SHAFT' AND step_id='OP10' ORDER BY position
                """, String.class)).containsExactly("CK6140", "CK6150");
        assertThat(jdbc.queryForList("""
                SELECT resource_id FROM aps_order_step_resource
                WHERE order_id='WO-001' AND step_id='OP10' ORDER BY position
                """, String.class)).containsExactly("CK6150");
        assertThat(jdbc.queryForObject("""
                SELECT days FROM aps_order_agreed_day WHERE order_id='DEFERRED' AND step_id='OP30'
                """, Integer.class)).isEqualTo(6);
        assertOrderHours(jdbc, hours);
    }

    private void assertOrderHours(JdbcTemplate jdbc, int hours) {
        assertThat(jdbc.queryForObject("SELECT total_hours FROM aps_work_order WHERE id='WO-001'",
                java.math.BigDecimal.class)).isEqualByComparingTo(Integer.toString(hours));
    }
}
