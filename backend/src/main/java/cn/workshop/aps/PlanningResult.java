package cn.workshop.aps;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record PlanningResult(List<Task> tasks, List<OrderSummary> orders, List<String> issues) {
    public record Task(String orderId, String productId, String stepId, String stepName,
                       String resourceId, String type, LocalDate date, LocalDate endDate,
                       int quantity, BigDecimal hours, BigDecimal availableHours) {}
    public record OrderSummary(String orderId, String productId, int quantity, BigDecimal totalHours,
                               LocalDate dueDate, LocalDate finishDate, Integer lateDays) {}
}
