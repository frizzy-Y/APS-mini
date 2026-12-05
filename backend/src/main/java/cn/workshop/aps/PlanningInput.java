package cn.workshop.aps;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Complete input snapshot for one planning run. ISO weekday 1 is Monday. */
public record PlanningInput(LocalDate startDate, List<Machine> machines, List<Supplier> suppliers,
                            FactoryCalendar calendar, List<Product> products, List<Order> orders,
                            List<Loss> losses, List<Feedback> feedback, Integer horizonDays) {
    public record Machine(String id, String name, String capability, BigDecimal dailyHours, Boolean active,
                          String type) {
        public Machine(String id, String name, String capability, BigDecimal dailyHours, Boolean active) {
            this(id, name, capability, dailyHours, active, null);
        }
    }
    public record Supplier(String id, String name, String capability, Boolean active, List<Band> bands) {}
    public record Band(Integer minQty, Integer maxQty, Integer days) {}
    public record FactoryCalendar(List<Integer> weekdays, Map<LocalDate, Boolean> exceptions) {}
    public record Product(String id, String name, List<Step> steps) {}
    public record Step(String id, String name, String capability, String type, BigDecimal share,
                       List<Resource> resources) {}
    public record Resource(String id, BigDecimal share) {}
    public record Order(String id, String productId, Integer quantity, BigDecimal totalHours,
                        LocalDate dueDate, String priority, LocalDate startDate, Integer planQuantity,
                        List<Step> steps, Map<String, Integer> agreedDays, Boolean included) {
        public Order(String id, String productId, Integer quantity, BigDecimal totalHours,
                     LocalDate dueDate, String priority, LocalDate startDate, Integer planQuantity,
                     List<Step> steps, Map<String, Integer> agreedDays) {
            this(id, productId, quantity, totalHours, dueDate, priority, startDate, planQuantity, steps, agreedDays, null);
        }
    }
    public record Loss(String machineId, LocalDate date, BigDecimal hours, String eventId, String reason) {
        public Loss(String machineId, LocalDate date, BigDecimal hours, String eventId) {
            this(machineId, date, hours, eventId, null);
        }
    }
    public record Feedback(String orderId, String stepId, Integer quantity, LocalDate asOfDate) {}
}
