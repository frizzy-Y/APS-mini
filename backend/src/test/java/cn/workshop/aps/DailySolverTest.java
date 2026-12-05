package cn.workshop.aps;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static cn.workshop.aps.PlanningInput.*;
import static cn.workshop.aps.PlanningResult.*;
import static org.junit.jupiter.api.Assertions.*;

class DailySolverTest {
    private static final LocalDate START = LocalDate.of(2026, 11, 25);
    private static final FactoryCalendar WEEK = new FactoryCalendar(List.of(1, 2, 3, 4, 5), Map.of());
    private static final DailySolver SOLVER = new DailySolver();

    private static BigDecimal dec(String raw) { return new BigDecimal(raw); }
    private static Resource resource(String id, String share) { return new Resource(id, dec(share)); }
    private static final List<Machine> MACHINES = List.of(
            new Machine("CK6140", "车床一", "车削", dec("8"), true),
            new Machine("CK6150", "车床二", "车削", dec("8"), true),
            new Machine("X5032", "铣床", "铣削", dec("8"), true));
    private static final Step TURN = new Step("TURN", "车削", "车削", "INTERNAL", dec("60"),
            List.of(resource("CK6140", "50"), resource("CK6150", "50")));
    private static final Step MILL = new Step("MILL", "铣削", "铣削", "INTERNAL", dec("40"),
            List.of(resource("X5032", "100")));
    private static final Step ONE = new Step("T", "车削", "车削", "INTERNAL", dec("100"),
            List.of(resource("CK6140", "100")));

    private static Order order(String id, int qty, String hours, Integer planned, String priority) {
        return new Order(id, "SHAFT", qty, dec(hours), START.plusDays(1), priority, null, planned, null, null);
    }

    private static PlanningInput input(List<Step> route, List<Order> orders, List<Loss> losses, List<Feedback> feedback) {
        return new PlanningInput(START, MACHINES, List.of(), WEEK, List.of(new Product("SHAFT", "轴", route)),
                orders, losses, feedback, 14);
    }

    private static void assertHours(String expected, BigDecimal actual) {
        assertEquals(0, dec(expected).compareTo(actual), "实际工时 " + actual);
    }

    private static List<Task> successfulTasks(PlanningInput input) {
        PlanningResult result = SOLVER.solve(input);
        assertTrue(result.issues().isEmpty(), () -> result.issues().toString());
        return result.tasks();
    }

    @Test void fiveShaftsShareWholeOrderHoursAndRoundIntegerPieces() {
        var input = input(List.of(TURN, MILL), List.of(order("WO-001", 5, "2", null, "P2")), List.of(), List.of());
        var result = SOLVER.solve(input);
        assertTrue(result.issues().isEmpty(), () -> result.issues().toString());
        assertEquals(List.of("CK6140", "CK6150", "X5032"), result.tasks().stream().map(Task::resourceId).toList());
        assertEquals(List.of(3, 2, 5), result.tasks().stream().map(Task::quantity).toList());
        assertHours("0.72", result.tasks().get(0).hours());
        assertHours("0.48", result.tasks().get(1).hours());
        assertHours("0.8", result.tasks().get(2).hours());
        assertEquals(START, result.orders().get(0).finishDate());
        assertEquals(0, result.orders().get(0).lateDays());
    }

    @Test void partialBatchAndProgressReduceOnlyTheCorrespondingWork() {
        var order = order("WO-001", 5, "2", 3, "P2");
        var result = SOLVER.solve(input(List.of(TURN, MILL), List.of(order), List.of(),
                List.of(new Feedback(order.id(), "TURN", 3, START.minusDays(1)))));
        assertTrue(result.issues().isEmpty(), () -> result.issues().toString());
        assertEquals(1, result.tasks().size());
        Task task = result.tasks().get(0);
        assertEquals("MILL", task.stepId());
        assertEquals(3, task.quantity());
        assertHours("0.48", task.hours());
        assertHours("1.2", result.orders().get(0).totalHours());
    }

    @Test void cumulativeProductionAcrossDaysPreservesPiecesAndHours() {
        var tasks = successfulTasks(input(List.of(ONE), List.of(order("LONG", 2, "12", null, "P2")), List.of(), List.of()));
        assertEquals(List.of(1, 1), tasks.stream().map(Task::quantity).toList());
        assertEquals(List.of(START, START.plusDays(1)), tasks.stream().map(Task::date).toList());
        assertHours("8", tasks.get(0).hours());
        assertHours("4", tasks.get(1).hours());
    }

    @Test void holidayAndRepeatedDowntimeApplyOnceAndUrgentOrderKeepsCapacity() {
        var orders = List.of(order("NORMAL", 2, "8", null, "P2"), order("RUSH", 1, "4", null, "P1"));
        var loss = new Loss("CK6140", START, dec("4"), "failure-1");
        var calendar = new FactoryCalendar(WEEK.weekdays(), Map.of(START.plusDays(1), false));
        var input = new PlanningInput(START, MACHINES, List.of(), calendar, List.of(new Product("SHAFT", "轴", List.of(ONE))),
                orders, List.of(loss, loss), List.of(), 14);
        var result = SOLVER.solve(input);
        assertTrue(result.issues().isEmpty(), () -> result.issues().toString());
        assertEquals(List.of("RUSH", "NORMAL"), result.tasks().stream().map(Task::orderId).toList());
        assertEquals(List.of(START, START.plusDays(2)), result.tasks().stream().map(Task::date).toList());
        assertHours("4", result.tasks().get(0).availableHours());
        assertEquals(1, result.orders().get(1).lateDays());
    }

    @Test void bothTurningMachinesMustFinishBeforeMillingCanUseTheSameDay() {
        var loss = new Loss("CK6140", START, dec("8"), null);
        var tasks = successfulTasks(input(List.of(TURN, MILL), List.of(order("WO-001", 5, "2", null, "P2")),
                List.of(loss), List.of()));
        assertEquals(List.of(START.plusDays(1), START, START.plusDays(1)), tasks.stream().map(Task::date).toList());
    }

    @Test void negotiatedOutsourceWaitsForWholeWorkingDaysAndReleasesOnTheFollowingDay() {
        LocalDate friday = LocalDate.of(2026, 11, 27);
        var supplier = new Supplier("S", "热处理厂", "热处理", true, List.of(new Band(1, null, null)));
        var outsourced = new Step("HEAT", "热处理", "热处理", "OUTSOURCE", dec("60"), List.of(resource("S", "100")));
        var product = new Product("SHAFT", "轴", List.of(outsourced, MILL));
        var order = new Order("O", "SHAFT", 1, dec("2"), friday, "P2", null, null, null, Map.of("HEAT", 2));
        var result = SOLVER.solve(new PlanningInput(friday, MACHINES, List.of(supplier), WEEK, List.of(product), List.of(order),
                List.of(), List.of(), 14));
        assertTrue(result.issues().isEmpty(), () -> result.issues().toString());
        assertEquals(friday, result.tasks().get(0).date());
        assertEquals(friday.plusDays(3), result.tasks().get(0).endDate());
        assertEquals(friday.plusDays(4), result.tasks().get(1).date());
        assertNull(result.tasks().get(0).availableHours());
    }

    @Test void aMissingNegotiatedLeadTimeAndInsufficientCapacityDoNotReturnPartialPlans() {
        var supplier = new Supplier("S", "厂", "车削", true, List.of(new Band(1, 99, null)));
        var step = new Step("T", "车削", "车削", "OUTSOURCE", dec("100"), List.of(resource("S", "100")));
        var orders = List.of(order("S1", 1, "1", null, "P1"));
        var result = SOLVER.solve(new PlanningInput(START, MACHINES, List.of(supplier), WEEK,
                List.of(new Product("SHAFT", "轴", List.of(step))), orders, List.of(), List.of(), 7));
        assertTrue(result.issues().get(0).contains("协商周期"));
        assertTrue(result.tasks().isEmpty());
        var shortage = SOLVER.solve(input(List.of(ONE), List.of(order("A", 1, "1", null, "P1"),
                order("B", 50, "150", null, "P2")), List.of(), List.of()));
        assertTrue(shortage.issues().get(0).contains("产能不足"));
        assertTrue(shortage.tasks().isEmpty());
        assertTrue(shortage.orders().isEmpty());
    }

    @Test void inaccurateSharesAndInconsistentFeedbackAreRejectedBeforeScheduling() {
        var orders = List.of(order("W", 5, "2", null, "P2"));
        assertTrue(SOLVER.validate(input(List.of(TURN), orders, List.of(), List.of())).get(0).contains("100%"));
        var feedback = List.of(new Feedback("W", "MILL", 1, START.minusDays(1)));
        assertTrue(SOLVER.validate(input(List.of(TURN, MILL), orders, List.of(), feedback)).get(0).contains("前序"));
    }

    @Test void orderOverridesDoNotChangeOtherOrdersResourceDistribution() {
        var override = new Step("TURN", "车削", "车削", "INTERNAL", dec("60"), List.of(resource("CK6150", "100")));
        var special = new Order("A", "SHAFT", 5, dec("2"), START, "P1", null, null, List.of(override, MILL), null);
        var other = order("B", 5, "2", null, "P2");
        var tasks = successfulTasks(input(List.of(TURN, MILL), List.of(special, other), List.of(), List.of()));
        var turning = tasks.stream().filter(t -> t.stepId().equals("TURN")).toList();
        assertEquals(List.of("CK6150", "CK6140", "CK6150"), turning.stream().map(Task::resourceId).toList());
        assertEquals(List.of(5, 3, 2), turning.stream().map(Task::quantity).toList());
        assertHours("1.2", turning.get(0).hours());
    }

    @Test void lowerPriorityTaskUsesGapsWithoutDelayingHigherPrioritySuccessor() {
        var turning = new Step("T", "车削", "车削", "INTERNAL", dec("75"), List.of(resource("CK6140", "100")));
        var milling = new Step("M", "铣削", "铣削", "INTERNAL", dec("25"), List.of(resource("X5032", "100")));
        var millOnly = new Step("M", "铣削", "铣削", "INTERNAL", dec("100"), List.of(resource("X5032", "100")));
        var lower = new Order("L", "SHAFT", 2, dec("8"), START, "P3", null, null, List.of(millOnly), null);
        var higher = order("H", 1, "8", null, "P1");
        var tasks = successfulTasks(input(List.of(turning, milling), List.of(lower, higher), List.of(), List.of()));
        var resourceDays = tasks.stream().filter(t -> t.resourceId().equals("X5032")).toList();
        assertEquals(List.of("H", "L", "L"), resourceDays.stream().map(Task::orderId).toList());
        assertEquals(List.of(START, START, START.plusDays(1)), resourceDays.stream().map(Task::date).toList());
        assertHours("2", resourceDays.get(0).hours());
        assertHours("6", resourceDays.get(1).hours());
        assertHours("2", resourceDays.get(2).hours());
    }

    @Test void deferredNewOrderStaysInThePoolWithoutUsingCapacity() {
        var deferred = new Order("D", "SHAFT", 1, dec("8"), START, "P1", null, null, null, null, false);
        var defaultIncluded = order("S", 1, "8", null, "P2");
        var input = input(List.of(ONE), List.of(deferred, defaultIncluded), List.of(), List.of());
        var result = SOLVER.solve(input);
        assertTrue(result.issues().isEmpty(), () -> result.issues().toString());
        assertEquals(List.of("S"), result.orders().stream().map(OrderSummary::orderId).toList());
        assertEquals(START, result.tasks().get(0).date());
        assertEquals(2, input.orders().size());
        var none = SOLVER.solve(input(List.of(ONE), List.of(deferred), List.of(), List.of()));
        assertTrue(none.issues().get(0).contains("至少一张"));
        assertTrue(none.tasks().isEmpty());
    }
}
