package ru.trkpo.goals.goals.service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.trkpo.goals.common.error.ApiException;
import ru.trkpo.goals.common.error.ErrorCode;
import ru.trkpo.goals.goals.domain.CreatedGoal;
import ru.trkpo.goals.goals.domain.GoalCreate;
import ru.trkpo.goals.goals.domain.GoalPage;
import ru.trkpo.goals.goals.domain.GoalReflection;
import ru.trkpo.goals.goals.domain.GoalUpdate;
import ru.trkpo.goals.goals.domain.GoalView;
import ru.trkpo.goals.goals.persistence.GoalStore;

@Service
public class GoalsService {

  private static final Set<String> REFLECTION_RESULTS = Set.of("came_true", "partially", "failed");
  private static final String REFLECTION_FACT_TOO_LONG =
      "Текст итога должен быть не длиннее 3000 символов";

  private final GoalStore store;
  private final Clock clock;

  public GoalsService(GoalStore store, Clock clock) {
    this.store = store;
    this.clock = clock;
  }

  @Transactional
  public CreatedGoal create(UUID userId, GoalCreate goal) {
    return store.insert(userId, goal);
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
    }
    var view =
        store.findView(goalId, userId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
    return new UpdateOutcome(view, null);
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
      }
      case "active" -> {
        if (!"completed".equals(targetStatus)) {
          throw new ApiException(ErrorCode.INVALID_STATUS_TRANSITION);
        }
        validateReflection(reflection);
        store.insertReflection(goalId, reflection, now);
        store.updateStatus(goalId, "completed", now, now);
        if (reflection.publishToFeed()) {
          store.insertPublication(goalId, userId, now);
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
    store.insertDeletionSignals(goalId);
    store.delete(goalId);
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
