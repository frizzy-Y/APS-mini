package cn.workshop.aps;

import static cn.workshop.aps.PlanningApi.*;
import static org.springframework.http.HttpStatus.*;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PlanningService implements ApplicationRunner {
    private final WorkspaceMapper workspaces;
    private final PlanMapper plans;
    private final ObjectMapper json;
    private final TransactionTemplate transaction;
    private final DailySolver solver = new DailySolver();

    public PlanningService(WorkspaceMapper workspaces, PlanMapper plans, ObjectMapper json,
                           TransactionTemplate transaction) {
        this.workspaces = workspaces;
        this.plans = plans;
        this.json = json;
        this.transaction = transaction;
    }

    @Override
    public void run(ApplicationArguments args) throws IOException {
        try (var stream = new ClassPathResource("demo.json").getInputStream()) {
            PlanningInput seed = json.readValue(stream, PlanningInput.class);
            String snapshot = encode(seed);
            transaction.executeWithoutResult(tx -> {
                if (workspaces.initialize(snapshot) == 1) {
                    workspaces.insertCatalog(snapshot);
                }
            });
        }
    }

    public Workspace workspace() {
        return view(workspaces.current());
    }

    public Workspace save(Edit edit) {
        validateEdit(edit);
        String snapshot = encode(edit.input());
        return transaction.execute(tx -> {
            WorkspaceMapper.Head previous = workspaces.lock();
            requireRevision(previous, edit.revision());
            requirePublishedWork(edit.input(), previous.publishedId());
            replaceWorkspace(snapshot, previous.publishedId());
            return view(workspaces.current());
        });
    }

    public Plan calculate(Edit edit) {
        validateEdit(edit);
        String snapshot = encode(edit.input());
        Plan matching = transaction.execute(tx -> {
            WorkspaceMapper.Head observed = workspaces.lock();
            requireRevision(observed, edit.revision());
            requirePublishedWork(edit.input(), observed.publishedId());
            Long id = plans.findDraft(edit.revision(), snapshot);
            return id == null ? null : plan(id);
        });
        if (matching != null) return matching;
        // Running CP-SAT outside the transaction keeps the workspace available to other planners.
        PlanningResult result = solver.solve(edit.input());
        if (!result.issues().isEmpty()) {
            throw new ApiFailure(UNPROCESSABLE_ENTITY, result.issues().get(0), result.issues());
        }
        String output = encode(result);
        return transaction.execute(tx -> {
            WorkspaceMapper.Head head = workspaces.lock();
            requireRevision(head, edit.revision());
            Long existing = plans.findDraft(edit.revision(), snapshot);
            long id = existing != null ? existing : plans.create(head.publishedId(), head.revision(), snapshot, output);
            return plan(id);
        });
    }

    public List<Summary> list() {
        return plans.selectList(Wrappers.<PlanRow>lambdaQuery()
                .select(PlanRow::getId, PlanRow::getBaseId, PlanRow::getRevision, PlanRow::getStatus,
                        PlanRow::getCreatedAt)
                .orderByDesc(PlanRow::getId)).stream().map(row -> new Summary(row.getId(), row.getBaseId(),
                        row.getRevision(), row.getStatus(), row.getCreatedAt())).toList();
    }

    public Plan plan(long id) {
        PlanRow row = row(id);
        return new Plan(row.getId(), row.getBaseId(), row.getRevision(), row.getStatus(), row.getCreatedAt(),
                decode(row.getInputJson(), PlanningInput.class), decode(row.getResultJson(), PlanningResult.class));
    }

    public Plan publish(long id) {
        return transaction.execute(tx -> {
            WorkspaceMapper.Head head = workspaces.lock();
            if (Objects.equals(id, head.publishedId())) {
                return plan(id);
            }
            PlanRow draft = row(id);
            if (!"DRAFT".equals(draft.getStatus())) {
                throw new ApiFailure(CONFLICT, "只有候选方案可以发布。");
            }
            requireRevision(head, draft.getRevision());
            if (!Objects.equals(head.publishedId(), draft.getBaseId())) {
                throw new ApiFailure(CONFLICT, "有效计划已经改变，请刷新并重新试算。");
            }
            if (head.publishedId() != null) {
                plans.changeStatus(head.publishedId(), "ARCHIVED");
            }
            plans.changeStatus(id, "PUBLISHED");
            replaceWorkspace(draft.getInputJson(), id);
            return plan(id);
        });
    }

    private void validateEdit(Edit edit) {
        if (edit == null || edit.input() == null || edit.revision() == null || edit.revision() < 0) {
            throw new ApiFailure(BAD_REQUEST, "请同时提交工作区版本 revision 和完整排程输入 input。");
        }
        List<String> issues = solver.validate(edit.input());
        if (!issues.isEmpty()) {
            throw new ApiFailure(UNPROCESSABLE_ENTITY, issues.get(0), issues);
        }
    }

    private record Operation(String orderId, String stepId) {}

    private void requirePublishedWork(PlanningInput input, Long publishedId) {
        if (publishedId == null) return;
        PlanRow published = row(publishedId);
        PlanningResult publishedResult = decode(published.getResultJson(), PlanningResult.class);
        Set<String> reserved = publishedResult.orders().stream().map(PlanningResult.OrderSummary::orderId)
                .collect(Collectors.toSet());
        Set<String> included = input.orders() == null ? Set.of()
                : input.orders().stream().filter(o -> !Boolean.FALSE.equals(o.included()))
                        .map(PlanningInput.Order::id).collect(Collectors.toSet());
        List<String> missing = reserved.stream().filter(id -> !included.contains(id)).sorted().toList();
        if (!missing.isEmpty()) {
            throw new ApiFailure(UNPROCESSABLE_ENTITY, "请保留并勾选已发布工单，以计入已占产能：" + String.join("、", missing));
        }
        PlanningInput previous = decode(published.getInputJson(), PlanningInput.class);
        if (previous.feedback() == null || previous.feedback().isEmpty()) return;
        Map<Operation, Integer> quantities = input.feedback() == null ? Map.of() :
                input.feedback().stream().collect(Collectors.toMap(
                        f -> new Operation(f.orderId(), f.stepId()), PlanningInput.Feedback::quantity));
        for (var confirmed : previous.feedback()) {
            if (confirmed.quantity() == 0 || !reserved.contains(confirmed.orderId())) continue;
            var operation = new Operation(confirmed.orderId(), confirmed.stepId());
            if (quantities.getOrDefault(operation, 0) < confirmed.quantity()) {
                throw new ApiFailure(UNPROCESSABLE_ENTITY, confirmed.orderId() + "/" + confirmed.stepId()
                        + " 已确认完成 " + confirmed.quantity() + " 件，新版累计完成数不得减少。");
            }
            if (input.startDate().isBefore(previous.startDate())) {
                throw new ApiFailure(UNPROCESSABLE_ENTITY, "存在已确认完工实绩，重排起点不得早于原计划起点。");
            }
        }
    }

    // Call after locking the singleton workspace. Children belong to this active catalog;
    // immutable plan snapshots and their references are kept separately in aps_plan.
    private void replaceWorkspace(String snapshot, Long publishedId) {
        workspaces.clearOrders();
        workspaces.clearProducts();
        workspaces.clearMachines();
        workspaces.insertCatalog(snapshot);
        workspaces.replace(snapshot, publishedId);
    }

    private void requireRevision(WorkspaceMapper.Head head, long expected) {
        if (head.revision() != expected) {
            throw new ApiFailure(CONFLICT, "工作区版本已从 " + expected + " 更新为 " + head.revision()
                    + "，请刷新数据并重新试算。");
        }
    }

    private Workspace view(WorkspaceMapper.Row row) {
        return new Workspace(row.revision(), decode(row.inputJson(), PlanningInput.class), row.publishedId());
    }

    private PlanRow row(long id) {
        PlanRow row = plans.selectById(id);
        if (row == null) throw new ApiFailure(NOT_FOUND, "未找到计划版本 " + id);
        return row;
    }

    private String encode(Object object) {
        try { return json.writeValueAsString(object); }
        catch (JsonProcessingException e) { throw new IllegalStateException("无法序列化排程快照", e); }
    }

    private <T> T decode(String value, Class<T> type) {
        try { return json.readValue(value, type); }
        catch (JsonProcessingException e) { throw new IllegalStateException("计划快照格式错误", e); }
    }
}
