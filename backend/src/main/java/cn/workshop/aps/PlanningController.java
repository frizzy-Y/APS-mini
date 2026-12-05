package cn.workshop.aps;

import static cn.workshop.aps.PlanningApi.*;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.springframework.core.io.ClassPathResource;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class PlanningController {
    private final PlanningService service;
    private final List<PlanningInput.Order> erpDemo;

    public PlanningController(PlanningService service, ObjectMapper json) throws IOException {
        this.service = service;
        try (var stream = new ClassPathResource("erp-demo.json").getInputStream()) {
            this.erpDemo = json.readValue(stream, new TypeReference<>() {});
        }
    }

    @GetMapping("/workspace")
    Workspace workspace() { return service.workspace(); }

    @PutMapping("/workspace")
    Workspace save(@RequestBody Edit edit) { return service.save(edit); }

    @GetMapping("/plans")
    List<Summary> list() { return service.list(); }

    @PostMapping("/plans")
    Plan calculate(@RequestBody Edit edit) { return service.calculate(edit); }

    @GetMapping("/plans/{id}")
    Plan plan(@PathVariable long id) { return service.plan(id); }

    @PostMapping("/plans/{id}/publish")
    Plan publish(@PathVariable long id) { return service.publish(id); }

    @GetMapping("/erp/orders")
    List<PlanningInput.Order> erpOrders() { return erpDemo; }

    @GetMapping("/mes/events")
    MesEvents mesEvents() {
        var sampleDate = LocalDate.of(2026, 11, 25);
        return new MesEvents(List.of(new PlanningInput.Loss("CK6140", sampleDate, BigDecimal.valueOf(2),
                        "MES-DEMO-001", "主轴故障检修")),
                List.of(new PlanningInput.Feedback("WO-001", "OP10", 2, sampleDate)));
    }

    @GetMapping("/agent/providers")
    List<Provider> providers() {
        return List.of(new Provider("deepseek", "DeepSeek", "RESERVED", "API_KEY"),
                       new Provider("kimi", "Kimi", "RESERVED", "API_KEY"));
    }
}
