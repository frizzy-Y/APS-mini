package cn.workshop.aps;

import com.google.ortools.Loader;
import com.google.ortools.sat.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Function;
import static cn.workshop.aps.PlanningInput.*;
import static cn.workshop.aps.PlanningResult.*;

/** Priority dispatch across orders; CP-SAT allocates each resource's work to finite calendar slots. */
public final class DailySolver {
    private static final long SCALE = 1_000_000L;
    private static final long DAY = 24 * SCALE;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private record MachineDay(String id, LocalDate day) {}
    private record StepKey(String order, String step) {}
    private record Span(long start, long end) {}
    private record DailyWork(long work, int quantity) {}

    public List<String> validate(PlanningInput input) {
        try {
            new Run(input);
            return List.of();
        } catch (IllegalArgumentException | ArithmeticException ex) {
            return List.of(ex.getMessage());
        }
    }

    public PlanningResult solve(PlanningInput input) {
        try {
            return new Run(input).solve();
        } catch (IllegalArgumentException | ArithmeticException ex) {
            return new PlanningResult(List.of(), List.of(), List.of(ex.getMessage()));
        }
    }

    private static void require(boolean valid, String message) {
        if (!valid) throw new IllegalArgumentException(message);
    }
    private static boolean named(String s) { return s != null && !s.isBlank(); }
    private static <T> List<T> optional(List<T> list) { return list == null ? List.of() : list; }
    private static <T> Map<String,T> index(List<T> items, Function<T,String> key, String kind) {
        var result = new LinkedHashMap<String,T>();
        for (T item : optional(items)) {
            require(item != null && named(key.apply(item)), kind + "编号不能为空");
            String id = key.apply(item);
            require(result.putIfAbsent(id, item) == null, kind + "编号重复：" + id);
        }
        return result;
    }
    private static BigDecimal hours(long ticks) { return BigDecimal.valueOf(ticks, 6).stripTrailingZeros(); }
    private static long ticks(BigDecimal hours, String label) {
        require(hours != null && hours.signum() >= 0, label + "工时须为非负数");
        try {
            return hours.movePointRight(6).longValueExact();
        } catch (ArithmeticException error) {
            throw new IllegalArgumentException(label + "工时超出整数范围或超过六位小数");
        }
    }
    private static long fraction(long value, long numerator, long denominator) {
        return BigDecimal.valueOf(value).multiply(BigDecimal.valueOf(numerator))
                .divide(BigDecimal.valueOf(denominator), 0, RoundingMode.HALF_UP).longValueExact();
    }
    private static <T> void checkShares(List<T> items, Function<T,BigDecimal> share, String label) {
        BigDecimal sum = BigDecimal.ZERO;
        for (T item : items) {
            BigDecimal v = share.apply(item);
            require(v != null && v.signum() >= 0 && v.compareTo(HUNDRED) <= 0, label + "占比须在 0–100 之间");
            sum = sum.add(v);
        }
        require(sum.compareTo(HUNDRED) == 0, label + "合计 " + sum.toPlainString() + "%，应为 100%");
    }
    private static int[] distribute(int quantity, List<Resource> resources) {
        int[] counts = new int[resources.size()];
        List<BigDecimal> fractions = new ArrayList<>();
        List<Integer> order = new ArrayList<>();
        int remainder = quantity;
        for (int i = 0; i < resources.size(); i++) {
            BigDecimal exact = resources.get(i).share().multiply(BigDecimal.valueOf(quantity)).movePointLeft(2);
            counts[i] = exact.intValue();
            remainder -= counts[i];
            fractions.add(exact.subtract(BigDecimal.valueOf(counts[i])));
            order.add(i);
        }
        order.sort(Comparator.<Integer, BigDecimal>comparing(fractions::get).reversed());
        for (int i = 0; i < remainder; i++) counts[order.get(i)]++;
        return counts;
    }

    private static final class Run {
        final PlanningInput input;
        final int horizon;
        final Map<String,Machine> machines;
        final Map<String,Supplier> suppliers;
        final Map<String,Product> products;
        final Map<String,Order> orders;
        final Map<MachineDay,Long> lost = new HashMap<>();
        final Map<MachineDay,List<Span>> occupied = new HashMap<>();
        final Map<StepKey,Feedback> completed = new HashMap<>();
        final List<Task> tasks = new ArrayList<>();
        final List<OrderSummary> summaries = new ArrayList<>();

        Run(PlanningInput in) {
            require(in != null && in.startDate() != null, "请填写本次起排日");
            input = in;
            horizon = in.horizonDays() == null ? 366 : in.horizonDays();
            require(horizon > 0 && horizon <= 3660, "计划搜索范围须为 1–3660 天");
            var calendar = in.calendar();
            require(calendar != null && calendar.weekdays() != null, "请配置工厂工作日历");
            for (Integer day : calendar.weekdays()) require(day != null && day >= 1 && day <= 7, "工作日编号须为 1–7");
            if (calendar.exceptions() != null) calendar.exceptions().forEach((k,v) -> require(k != null && v != null,"日历例外须包含日期及状态"));
            machines = index(in.machines(), Machine::id, "设备");
            suppliers = index(in.suppliers(), Supplier::id, "供应商");
            products = index(in.products(), Product::id, "产品");
            orders = index(in.orders(), Order::id, "工单");
            for (Machine m : machines.values()) {
                long capacity = ticks(m.dailyHours(), m.id());
                require(capacity <= DAY, m.id() + " 日产能不能超过 24 小时");
                require(named(m.capability()) && m.active() != null, m.id() + " 缺少加工能力或设备状态");
            }
            for (Supplier s : suppliers.values()) {
                require(named(s.capability()) && s.active() != null, s.id() + " 缺少工艺能力或合作状态");
                var bands = new ArrayList<>(optional(s.bands()));
                for (Band b : bands) require(b != null && b.minQty() != null && b.minQty() > 0 &&
                    (b.maxQty() == null || b.maxQty() >= b.minQty()) && (b.days() == null || b.days() > 0),
                    s.id() + " 数量档或周期不合法");
                bands.sort(Comparator.comparingInt(Band::minQty));
                int last = 0;
                for (Band b : bands) {
                    require(b.minQty() > last, s.id() + " 数量档重叠");
                    last = b.maxQty() == null ? Integer.MAX_VALUE : b.maxQty();
                }
            }
            for (Product p : products.values()) route(p.steps(), p.id());
            for (Order o : orders.values()) {
                require(products.containsKey(o.productId()), o.id() + " 未配置产品路线");
                require(o.quantity() != null && o.quantity() > 0 && ticks(o.totalHours(), o.id()) > 0, o.id() + " 数量和整单工时须大于零");
                require(o.planQuantity() == null || o.planQuantity() > 0 && o.planQuantity() <= o.quantity(), o.id() + " 本次排产量须在订单数量范围内");
                require(o.dueDate() != null && o.priority() != null && o.priority().matches("P[123]"), o.id() + " 缺交期或优先级 P1/P2/P3");
                if (o.steps() != null) route(o.steps(), o.id());
                if (o.agreedDays() != null) o.agreedDays().forEach((k,v) -> require(named(k) && v != null && v>0, o.id() + " 协商天数须为正整数"));
            }
            loadLosses();
            for (Feedback f : optional(in.feedback())) {
                require(f != null && orders.containsKey(f.orderId()), "完工反馈缺少有效工单");
                var o = orders.get(f.orderId());
                require(steps(o).stream().anyMatch(s -> s.id().equals(f.stepId())), o.id() + " 反馈工序不存在：" + f.stepId());
                require(f.quantity() != null && f.quantity() >= 0 && f.quantity() <= batch(o), o.id() + " 完成数量超出批量");
                require(f.asOfDate() == null || f.asOfDate().isBefore(input.startDate()), o.id() + " 反馈必须属于起排日以前");
                require(completed.putIfAbsent(new StepKey(o.id(),f.stepId()),f) == null, o.id() + " 同一工序只能提供一条累计完成数");
            }
            for (Order o : orders.values()) {
                int upstream = batch(o);
                for (var s : steps(o)) {
                    int qty = done(o,s);
                    require(qty <= upstream, o.id() + "/" + s.id() + " 已完成数超过前序完成数");
                    upstream = qty;
                }
            }
        }

        private List<Step> steps(Order o) { return o.steps() == null ? products.get(o.productId()).steps() : o.steps(); }
        private int batch(Order o) { return o.planQuantity() == null ? o.quantity() : o.planQuantity(); }
        private int done(Order o, Step s) {
            var f = completed.get(new StepKey(o.id(), s.id()));
            return f == null ? 0 : f.quantity();
        }
        private void route(List<Step> route, String label) {
            require(route != null && !route.isEmpty(), label + " 未配置工艺步骤");
            index(route, Step::id, label + " 工序");
            checkShares(route, Step::share, label + " 工序工时");
            for (var s : route) {
                String path = label + "/" + s.id();
                boolean internal = "INTERNAL".equals(s.type());
                require(internal || "OUTSOURCE".equals(s.type()), path + " 工序类型无效");
                require(named(s.capability()) && s.share().signum() > 0, path + " 缺少能力或工时占比");
                require(s.resources() != null && !s.resources().isEmpty(), path + " 无执行资源");
                index(s.resources(), Resource::id, path + " 资源");
                checkShares(s.resources(), Resource::share, path + " 资源配比");
                for (var r : s.resources()) {
                    String skill = internal && machines.containsKey(r.id()) ? machines.get(r.id()).capability() :
                        !internal && suppliers.containsKey(r.id()) ? suppliers.get(r.id()).capability() : null;
                    require(s.capability().equals(skill), path + " 资源不存在或加工能力不匹配：" + r.id());
                }
            }
        }
        private void loadLosses() {
            Map<String,Loss> seen = new HashMap<>();
            for (var e : optional(input.losses())) {
                require(e != null && machines.containsKey(e.machineId()) && e.date() != null, "设备损失工时记录缺少有效设备或日期");
                if (named(e.eventId())) {
                    var old = seen.putIfAbsent(e.eventId(),e);
                    if (old != null) {
                        require(e.machineId().equals(old.machineId()) && e.date().equals(old.date()) &&
                            e.hours() != null && e.hours().compareTo(old.hours()) == 0, e.eventId() + " 重复事件内容不一致");
                        continue;
                    }
                }
                var day = new MachineDay(e.machineId(),e.date());
                long total = lost.merge(day, ticks(e.hours(),e.machineId()), Math::addExact);
                require(total <= ticks(machines.get(e.machineId()).dailyHours(), e.machineId()), e.machineId() + " " + e.date() + " 损失工时超过设备日工时");
            }
        }
        private boolean working(LocalDate day) {
            var c = input.calendar();
            return c.exceptions() != null && c.exceptions().containsKey(day)
                ? c.exceptions().get(day) : c.weekdays().contains(day.getDayOfWeek().getValue());
        }
        private long capacity(Machine m, LocalDate day) {
            return working(day) ? ticks(m.dailyHours(),m.id()) - lost.getOrDefault(new MachineDay(m.id(),day),0L) : 0L;
        }
        PlanningResult solve() {
            var queue = orders.values().stream()
                    .filter(o -> !Boolean.FALSE.equals(o.included()))
                    .sorted(Comparator.comparing(Order::priority).thenComparing(Order::dueDate).thenComparing(Order::id))
                    .toList();
            require(!queue.isEmpty(), "请选择至少一张待排工单");
            Loader.loadNativeLibraries();
            for (Order o : queue) planOrder(o);
            return new PlanningResult(List.copyOf(tasks),List.copyOf(summaries),List.of());
        }
        private void planOrder(Order o) {
            int qty = batch(o);
            long budget = fraction(ticks(o.totalHours(),o.id()), qty, o.quantity());
            long firstDay = o.startDate() == null ? 0 : Math.max(0, ChronoUnit.DAYS.between(input.startDate(),o.startDate()));
            long release = Math.min(firstDay, horizon) * DAY;
            long lastBudget = 0;
            BigDecimal shares = BigDecimal.ZERO;
            LocalDate finish = null;
            for (Step step : steps(o)) {
                shares = shares.add(step.share());
                long cumulative = shares.multiply(BigDecimal.valueOf(budget)).movePointLeft(2).setScale(0,RoundingMode.HALF_UP).longValueExact();
                int remaining = qty - done(o,step);
                long work = fraction(cumulative - lastBudget,remaining,qty);
                lastBudget = cumulative;
                if (remaining == 0) {
                    finish = completed.get(new StepKey(o.id(),step.id())).asOfDate();
                    continue;
                }
                int[] counts = distribute(remaining,step.resources());
                long boundary = release, previousWork = 0;
                int assigned = 0;
                for (int i = 0; i < counts.length; i++) {
                    var r = step.resources().get(i);
                    boolean internal = "INTERNAL".equals(step.type());
                    if (r.share().signum() > 0)
                        require(internal ? machines.get(r.id()).active() : suppliers.get(r.id()).active(),
                            o.id() + "/" + step.id() + " 资源已停用：" + r.id() + "，请调整配比");
                    if (counts[i] == 0) continue;
                    assigned += counts[i];
                    long used = fraction(work, assigned, remaining);
                    long duration = used - previousWork;
                    previousWork = used;
                    require(duration > 0, o.id() + "/" + step.id() + " 分配工时小于百万分之一小时");
                    long end = internal
                        ? bookMachine(o,step,machines.get(r.id()),counts[i],duration,release)
                        : bookSupplier(o,step,suppliers.get(r.id()),counts[i],duration,release);
                    boundary = Math.max(boundary,end);
                }
                release = boundary;
                finish = input.startDate().plusDays((boundary-1)/DAY);
            }
            Integer late = finish == null ? null : Math.toIntExact(Math.max(0,ChronoUnit.DAYS.between(o.dueDate(),finish)));
            summaries.add(new OrderSummary(o.id(),o.productId(),qty,hours(budget),o.dueDate(),finish,late));
        }

        private long bookSupplier(Order o, Step s, Supplier supplier, int quantity, long work, long release) {
            String context = o.id()+"/"+s.id()+"/"+supplier.id();
            Band band = optional(supplier.bands()).stream().filter(b -> quantity >= b.minQty() &&
                (b.maxQty()==null || quantity<=b.maxQty())).findFirst().orElse(null);
            require(band != null, context + " 无匹配的外协数量档：" + quantity);
            Integer days = band.days() != null ? band.days() : o.agreedDays() == null ? null : o.agreedDays().get(s.id());
            require(days != null && days > 0, context + " 需要录入协商周期");
            long firstPossible = (release + DAY - 1)/DAY;
            int daysLeft = days;
            LocalDate first = null;
            for (long d = firstPossible; d < horizon; d++) {
                LocalDate day = input.startDate().plusDays(d);
                if (!working(day)) continue;
                if (first == null) first = day;
                if (--daysLeft == 0) {
                    tasks.add(new Task(o.id(),o.productId(),s.id(),s.name(),supplier.id(),s.type(),first,day,quantity,hours(work),null));
                    return (d+1)*DAY;
                }
            }
            throw new IllegalArgumentException(context + " 在计划范围内没有足够的外协工作日");
        }

        private long bookMachine(Order o, Step s, Machine m, int qty, long work, long release) {
            String context = o.id()+"/"+s.id()+"/"+m.id();
            List<Span> slots = new ArrayList<>();
            long free = 0;
            for (long d = release / DAY; d < horizon && free < work; d++) {
                LocalDate day = input.startDate().plusDays(d);
                long end = d*DAY + capacity(m,day);
                long cursor = Math.max(release,d*DAY);
                for (Span busy : occupied.getOrDefault(new MachineDay(m.id(),day),List.of())) {
                    if (busy.start() > cursor) {
                        slots.add(new Span(cursor,busy.start()));
                        free += busy.start()-cursor;
                    }
                    cursor = Math.max(cursor,busy.end());
                }
                if (cursor < end) {
                    slots.add(new Span(cursor,end));
                    free += end-cursor;
                }
            }
            require(free >= work, context + " 在未来 " + horizon + " 天内产能不足");
            // Sum of time-weighted daily allocations is minimal when earlier free slots are filled first.
            // Previous orders keep their booked intervals, including gaps before a late predecessor ends.
            CpModel model = new CpModel();
            IntVar[] allocation = new IntVar[slots.size()];
            LinearExprBuilder objective = LinearExpr.newBuilder();
            for (int i = 0; i < allocation.length; i++) {
                Span slot = slots.get(i);
                allocation[i] = model.newIntVar(0, Math.min(work,slot.end()-slot.start()), "work_" + i);
                objective.addTerm(allocation[i],i+1);
            }
            model.addEquality(LinearExpr.sum(allocation),work);
            model.minimize(objective);
            CpSolver solver = new CpSolver();
            solver.getParameters().setNumSearchWorkers(1).setMaxTimeInSeconds(10);
            CpSolverStatus status = solver.solve(model);
            require(status == CpSolverStatus.OPTIMAL, context + " 日产能分配求解未完成：" + status);
            long cumulative = 0, end = release;
            int finished = 0;
            Map<LocalDate,DailyWork> totals = new LinkedHashMap<>();
            for (int i = 0; i < slots.size(); i++) {
                long amount = solver.value(allocation[i]);
                if (amount == 0) continue;
                long start = slots.get(i).start();
                end = start + amount;
                LocalDate day = input.startDate().plusDays(start / DAY);
                var booked = occupied.computeIfAbsent(new MachineDay(m.id(),day), ignored -> new ArrayList<>());
                booked.add(new Span(start,end));
                booked.sort(Comparator.comparingLong(Span::start));
                cumulative += amount;
                int count = BigDecimal.valueOf(qty).multiply(BigDecimal.valueOf(cumulative)).divideToIntegralValue(BigDecimal.valueOf(work)).intValueExact();
                var prior = totals.getOrDefault(day,new DailyWork(0,0));
                totals.put(day,new DailyWork(prior.work()+amount,prior.quantity()+count-finished));
                finished = count;
            }
            totals.forEach((day,load) -> tasks.add(new Task(o.id(),o.productId(),s.id(),s.name(),m.id(),s.type(),day,day,
                    load.quantity(), hours(load.work()), hours(capacity(m,day)))));
            return end;
        }
    }
}
