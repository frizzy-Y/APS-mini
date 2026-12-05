package cn.workshop.aps;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.InputStream;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class DemoCatalogTest {
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    @Test
    void initialWorkspaceAndErpPoolUseTheSameProductsAndRouting() throws Exception {
        try (InputStream seed = getClass().getResourceAsStream("/demo.json");
             InputStream pool = getClass().getResourceAsStream("/erp-demo.json")) {
            ObjectNode input = (ObjectNode) json.readTree(seed);
            var solver = new DailySolver();
            var baseline = solver.solve(json.treeToValue(input, PlanningInput.class));
            assertThat(baseline.issues()).isEmpty();
            var hours = baseline.tasks().stream().collect(Collectors.toMap(
                    PlanningResult.Task::resourceId, t -> t.hours().toPlainString()));
            assertThat(hours).containsExactlyInAnyOrderEntriesOf(
                    Map.of("CK6140", "0.72", "CK6150", "0.48", "X5032", "0.8"));
            assertThat(baseline.orders().get(0).finishDate().toString()).isEqualTo("2026-11-25");

            ((ArrayNode) input.get("orders")).addAll((ArrayNode) json.readTree(pool));
            var imported = solver.solve(json.treeToValue(input, PlanningInput.class));
            assertThat(imported.issues()).isEmpty();
            assertThat(imported.orders()).extracting(PlanningResult.OrderSummary::orderId)
                    .containsExactlyInAnyOrder("WO-001", "WO-004", "WO-005", "WO-006");
            assertThat(imported.tasks()).anyMatch(t -> "OUTSOURCE".equals(t.type()) && "SUP-HT".equals(t.resourceId()));
        }
    }
}
