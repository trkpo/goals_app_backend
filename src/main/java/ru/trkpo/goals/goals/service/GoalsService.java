package ru.trkpo.goals.goals.service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.trkpo.goals.audit.service.AuditLog;
import ru.trkpo.goals.common.error.ApiException;
import ru.trkpo.goals.common.error.ErrorCode;
import ru.trkpo.goals.feed.service.FeedChangeNotifier;
import ru.trkpo.goals.goals.domain.CreatedGoal;
import ru.trkpo.goals.goals.domain.GoalCreate;
import ru.trkpo.goals.goals.domain.GoalPage;
import ru.trkpo.goals.goals.domain.GoalReflection;
import ru.trkpo.goals.goals.domain.GoalUpdate;
import ru.trkpo.goals.goals.domain.GoalView;
import ru.trkpo.goals.goals.persistence.GoalStore;
import ru.trkpo.goals.notifications.service.NotificationService;

@Service
public class GoalsService {

  private static final Set<String> REFLECTION_RESULTS = Set.of("came_true", "partially", "failed");
  private static final String REFLECTION_FACT_TOO_LONG =
      "Текст итога должен быть не длиннее 3000 символов";

  private final GoalStore store;
  private final Clock clock;
  private final AuditLog audit;
  private final FeedChangeNotifier feedChanges;
  private final NotificationService notifications;

  public GoalsService(
      GoalStore store,
      Clock clock,
      AuditLog audit,
      FeedChangeNotifier feedChanges,
      NotificationService notifications) {
    this.store = store;
    this.clock = clock;
    this.audit = audit;
    this.feedChanges = feedChanges;
    this.notifications = notifications;
  }

  @Transactional
  public CreatedGoal create(UUID userId, GoalCreate goal) {
    if (!store.lockActiveOwner(userId)) {
      throw new ApiException(ErrorCode.UNAUTHORIZED);
    }
    var created = store.insert(userId, goal);
    // В журнал не попадает пользовательский текст: записи неизменяемы и переживают удаление
    // аккаунта.
    audit.record(
        userId,
        AuditLog.EntityType.GOAL,
        created.id(),
        AuditLog.Operation.CREATE,
        Map.of("status", created.status()));
    notifications.syncGoalReminder(created.id());
    return created;
  }

  @Transactional(readOnly = true)
  public GoalPage list(UUID userId, List<String> statuses, String sort, int limit, String cursor) {
    var decoded = CursorCodec.decode(cursor);
    var rows = store.findPage(userId, statuses, "created_asc".equals(sort), decoded, limit);
    boolean hasMore = rows.size() > limit;
    var items = hasMore ? rows.subList(0, limit) : rows;
    String nextCursor = null;
    if (hasMore && !items.isEmpty()) {
      var last = items.get(items.size() - 1);
      nextCursor = CursorCodec.encode(last.createdAt(), last.id());
    }
    return new GoalPage(items, nextCursor, items.isEmpty());
  }

  @Transactional(readOnly = true)
  public GoalView get(UUID goalId, UUID userId) {
    return store.findView(goalId, userId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
  }

  @Transactional
  public UpdateOutcome update(UUID goalId, UUID userId, Long expectedVersion, GoalUpdate update) {
    var locked =
        store.lock(goalId, userId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
    if (expectedVersion == null && !"draft".equals(locked.status())) {
      throw new ApiException(ErrorCode.PRECONDITION_REQUIRED);
    }
    if (expectedVersion != null && expectedVersion.longValue() != locked.version()) {
      return new UpdateOutcome(null, locked.version());
    }
    if ("active".equals(locked.status()) && update.goalText() != null) {
      throw new ApiException(ErrorCode.GOAL_LOCKED, "goal_text");
    }
    if (update.plannedEndAt() != null && !update.plannedEndAt().isAfter(Instant.now(clock))) {
      throw new ApiException(ErrorCode.INVALID_PLANNED_END_AT, "planned_end_at");
    }
    if (!update.empty()) {
      store.update(goalId, update);
      audit.record(
          userId,
          AuditLog.EntityType.GOAL,
          goalId,
          AuditLog.Operation.UPDATE,
          changedFields(update));
      feedChanges.changedAfterCommit();
    }
    var view =
        store.findView(goalId, userId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
    return new UpdateOutcome(view, null);
  }

  /** Только имена изменённых полей: значения — пользовательский текст, в журнал не попадают. */
  private static Map<String, Object> changedFields(GoalUpdate update) {
    var fields = new ArrayList<String>();
    if (update.title() != null) {
      fields.add("title");
    }
    if (update.goalText() != null) {
      fields.add("goal_text");
    }
    if (update.pathText() != null) {
      fields.add("path_text");
    }
    if (update.expectedResult() != null) {
      fields.add("expected_result");
    }
    if (update.plannedEndAt() != null) {
      fields.add("planned_end_at");
    }
    return Map.of("fields", fields);
  }

  @Transactional
  public GoalView updateStatus(
      UUID goalId, UUID userId, String targetStatus, GoalReflection reflection) {
    var locked =
        store.lock(goalId, userId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
    Instant now = Instant.now(clock);
    switch (locked.status()) {
      case "draft" -> {
        if (!"active".equals(targetStatus)) {
          throw new ApiException(ErrorCode.INVALID_STATUS_TRANSITION);
        }
        if (reflection != null) {
          throw new ApiException(ErrorCode.INVALID_REQUEST, "reflection");
        }
        store.updateStatus(goalId, "active", null, now);
        audit.record(
            userId,
            AuditLog.EntityType.GOAL,
            goalId,
            AuditLog.Operation.UPDATE,
            Map.of("status", "active"));
        notifications.syncGoalReminder(goalId);
      }
      case "active" -> {
        if (!"completed".equals(targetStatus)) {
          throw new ApiException(ErrorCode.INVALID_STATUS_TRANSITION);
        }
        validateReflection(reflection);
        store.insertReflection(goalId, reflection, now);
        store.updateStatus(goalId, "completed", now, now);
        audit.record(
            userId,
            AuditLog.EntityType.GOAL,
            goalId,
            AuditLog.Operation.UPDATE,
            Map.of("status", "completed"));
        if (reflection.publishToFeed()) {
          UUID publicationId = store.insertPublication(goalId, userId, now);
          audit.record(
              userId,
              AuditLog.EntityType.POST,
              publicationId,
              AuditLog.Operation.CREATE,
              Map.of("goal_id", goalId.toString()));
          feedChanges.changedAfterCommit();
        }
      }
      case "completed" -> {
        if ("completed".equals(targetStatus) && reflection != null) {
          throw new ApiException(ErrorCode.REFLECTION_LOCKED);
        }
        throw new ApiException(ErrorCode.INVALID_STATUS_TRANSITION);
      }
      default -> throw new ApiException(ErrorCode.INVALID_STATUS_TRANSITION);
    }
    return store.findView(goalId, userId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
  }

  @Transactional
  public void delete(UUID goalId, UUID userId) {
    store.lock(goalId, userId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
    var publicationIds = store.publicationIds(goalId);
    store.insertDeletionSignals(goalId);
    store.delete(goalId);
    for (UUID publicationId : publicationIds) {
      audit.record(
          userId,
          AuditLog.EntityType.POST,
          publicationId,
          AuditLog.Operation.DELETE,
          Map.of("goal_id", goalId.toString()));
    }
    audit.record(userId, AuditLog.EntityType.GOAL, goalId, AuditLog.Operation.DELETE, Map.of());
    feedChanges.changedAfterCommit();
  }

  private static void validateReflection(GoalReflection reflection) {
    if (reflection == null) {
      throw new ApiException(ErrorCode.REFLECTION_REQUIRED);
    }
    if (reflection.result() == null || !REFLECTION_RESULTS.contains(reflection.result())) {
      throw new ApiException(ErrorCode.INVALID_REQUEST, "reflection.result");
    }
    if (("partially".equals(reflection.result()) || "failed".equals(reflection.result()))
        && (reflection.factText() == null || reflection.factText().isBlank())) {
      throw new ApiException(ErrorCode.FACT_REQUIRED, "reflection.fact_text");
    }
    if (reflection.factText() != null && reflection.factText().length() > 3000) {
      throw new ApiException(
          ErrorCode.TEXT_TOO_LONG, "reflection.fact_text", REFLECTION_FACT_TOO_LONG);
    }
    if (reflection.selfScore() == null
        || reflection.selfScore() < 1
        || reflection.selfScore() > 10) {
      throw new ApiException(ErrorCode.INVALID_SCORE, "reflection.self_score");
    }
  }

  public record UpdateOutcome(GoalView goal, Long conflictVersion) {}
}
