package cn.workshop.aps;

import java.time.OffsetDateTime;
import java.util.List;

public final class PlanningApi {
    private PlanningApi() {}

    public record Edit(Long revision, PlanningInput input) {}
    public record Workspace(long revision, PlanningInput input, Long publishedId) {}
    public record Plan(long id, Long baseId, long revision, String status, OffsetDateTime createdAt,
                       PlanningInput input, PlanningResult result) {}
    public record Summary(long id, Long baseId, long revision, String status, OffsetDateTime createdAt) {}
    public record Provider(String id, String name, String status, String authType) {}
    public record MesEvents(List<PlanningInput.Loss> losses, List<PlanningInput.Feedback> feedback) {}
}
