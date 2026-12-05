package cn.workshop.aps;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.DriverManager;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "APS_TEST_DATABASE_URL", matches = ".+")
class PlanningApiPostgresTest {
    // Each run owns its schema, even when the supplied PostgreSQL database hosts other workspaces.
    private static final String SCHEMA = "aps_test_" + UUID.randomUUID().toString().replace("-", "");
    private static final String URL = System.getenv("APS_TEST_DATABASE_URL");
    private static final String USER = System.getenv().getOrDefault("APS_TEST_DATABASE_USERNAME", "aps");
    private static final String PASSWORD = System.getenv().getOrDefault("APS_TEST_DATABASE_PASSWORD", "");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) throws Exception {
        executeSql("CREATE SCHEMA " + SCHEMA);
        registry.add("spring.datasource.url", () -> URL);
        registry.add("spring.datasource.username", () -> USER);
        registry.add("spring.datasource.password", () -> PASSWORD);
        registry.add("spring.datasource.hikari.schema", () -> SCHEMA);
    }

    @AfterAll
    static void removeOwnSchema() throws Exception {
        executeSql("DROP SCHEMA " + SCHEMA + " CASCADE");
    }

    private static void executeSql(String sql) throws Exception {
        try (var connection = DriverManager.getConnection(URL, USER, PASSWORD);
             var statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    @Autowired MockMvc http;
    @Autowired ObjectMapper json;

    @Test
    void plansAreIsolatedDeduplicatedAndPublishedAtomically() throws Exception {
        JsonNode initial = success(get("/api/workspace"));
        long revision = initial.get("revision").asLong();
        ObjectNode input = initial.get("input").deepCopy();
        assertThat(input.at("/orders/0/id").textValue()).isEqualTo("WO-001");
        assertThat(input.at("/machines/0/type").textValue()).isEqualTo("数控车床");
        assertThat(success(get("/api/erp/orders")).size()).isEqualTo(3);
        var loss = success(get("/api/mes/events")).at("/losses/0");
        assertThat(loss.get("eventId").textValue()).isEqualTo("MES-DEMO-001");
        assertThat(loss.get("reason").textValue()).isEqualTo("主轴故障检修");
        assertThat(success(get("/api/agent/providers")).get(0).get("status").textValue()).isEqualTo("RESERVED");

        ObjectNode edit = edit(revision, input);
        var executor = Executors.newFixedThreadPool(2);
        long baseline;
        try {
            Callable<Long> run = () -> success(withBody(post("/api/plans"), edit)).get("id").asLong();
            var first = executor.submit(run);
            var second = executor.submit(run);
            baseline = first.get();
            assertThat(second.get()).isEqualTo(baseline);
        } finally {
            executor.shutdownNow();
        }
        assertThat(success(get("/api/plans")).size()).isEqualTo(1);
        assertThat(success(get("/api/workspace"))).isEqualTo(initial);
        JsonNode result = success(get("/api/plans/" + baseline)).get("result");
        assertThat(result.get("tasks").size()).isEqualTo(3);
        assertThat(result.at("/orders/0/lateDays").asInt()).isZero();

        ObjectNode changed = input.deepCopy();
        ((ObjectNode) changed.at("/orders/0")).put("totalHours", 4);
        long competing = success(withBody(post("/api/plans"), edit(revision, changed))).get("id").asLong();
        success(post("/api/plans/" + baseline + "/publish"));
        success(post("/api/plans/" + baseline + "/publish"));
        request(post("/api/plans/" + competing + "/publish")).andExpect(status().isConflict());
        request(withBody(put("/api/workspace"), edit)).andExpect(status().isConflict());
        JsonNode head = success(get("/api/workspace"));
        assertThat(head.get("revision").asLong()).isEqualTo(revision + 1);
        assertThat(head.get("publishedId").asLong()).isEqualTo(baseline);
        assertThat(head.get("input")).isEqualTo(input);

        ObjectNode missing = input.deepCopy();
        missing.putArray("orders");
        request(withBody(post("/api/plans"), edit(revision + 1, missing))).andExpect(status().isUnprocessableEntity());
        request(withBody(put("/api/workspace"), edit(revision + 1, missing))).andExpect(status().isUnprocessableEntity());
        ObjectNode unselected = input.deepCopy();
        ((ObjectNode) unselected.at("/orders/0")).put("included", false);
        request(withBody(post("/api/plans"), edit(revision + 1, unselected))).andExpect(status().isUnprocessableEntity());
        var extra = (ObjectNode) success(get("/api/erp/orders")).get(0);
        extra.put("included", false);
        ((ArrayNode) changed.get("orders")).add(extra);
        var updated = success(withBody(put("/api/workspace"), edit(revision + 1, changed)));
        var replacement = success(withBody(post("/api/plans"), edit(updated.get("revision").asLong(), changed)));
        assertThat(replacement.get("input").get("orders").size()).isEqualTo(2);
        assertThat(replacement.get("result").get("orders").size()).isEqualTo(1);
        long replacementId = replacement.get("id").asLong();
        success(post("/api/plans/" + replacementId + "/publish"));
        var archived = success(get("/api/plans/" + baseline));
        assertThat(archived.get("status").textValue()).isEqualTo("ARCHIVED");
        assertThat(archived.get("input")).isEqualTo(input);
        assertThat(archived.get("result")).isEqualTo(result);
        assertThat(success(get("/api/workspace")).get("input")).isEqualTo(changed);
        request(post("/api/plans/" + baseline + "/publish")).andExpect(status().isConflict());

        ObjectNode progress = changed.deepCopy();
        ((ArrayNode) progress.get("orders")).remove(1);
        progress.put("startDate", "2026-11-27");
        progress.putArray("feedback").addObject().put("orderId", "WO-001").put("stepId", "OP10")
                .put("quantity", 2).put("asOfDate", "2026-11-26");
        long currentRevision = success(get("/api/workspace")).get("revision").asLong();
        var resumed = success(withBody(post("/api/plans"), edit(currentRevision, progress)));
        success(post("/api/plans/" + resumed.get("id").asLong() + "/publish"));
        progress.putArray("feedback");
        request(withBody(post("/api/plans"), edit(currentRevision + 1, progress)))
                .andExpect(status().isUnprocessableEntity());
    }

    private ObjectNode edit(long revision, ObjectNode input) {
        ObjectNode edit = json.createObjectNode().put("revision", revision);
        edit.set("input", input);
        return edit;
    }

    private MockHttpServletRequestBuilder withBody(MockHttpServletRequestBuilder builder, JsonNode body) {
        return builder.contentType(MediaType.APPLICATION_JSON).content(body.toString());
    }

    private ResultActions request(MockHttpServletRequestBuilder builder) throws Exception {
        return http.perform(builder);
    }

    private JsonNode success(MockHttpServletRequestBuilder builder) throws Exception {
        return json.readTree(request(builder).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
    }
}
