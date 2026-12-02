package ru.trkpo.goals.notifications.service;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.trkpo.goals.common.error.ApiException;
import ru.trkpo.goals.common.error.ErrorCode;
import ru.trkpo.goals.notifications.domain.GoalReminder;
import ru.trkpo.goals.notifications.domain.NotificationSettings;
import ru.trkpo.goals.notifications.persistence.NotificationStore;

@Service
public class NotificationService {

  private final NotificationStore store;
  private final Clock clock;

  public NotificationService(NotificationStore store, Clock clock) {
    this.store = store;
    this.clock = clock;
  }

  @Transactional
  public NotificationSettings settings(UUID userId) {
    store.ensureSettings(userId);
    return store.findSettings(userId);
  }

  @Transactional
  public NotificationSettings updateSettings(
      UUID userId,
      @Nullable Boolean emailDuplicateEnabled,
      @Nullable Integer defaultRemindAfterDays) {
    return store.updateSettings(
        userId, emailDuplicateEnabled, defaultRemindAfterDays, Instant.now(clock));
  }

  /** Создаёт напоминание по умолчанию и рассчитывает срок для активной цели. */
  @Transactional
  public void syncGoalReminder(UUID goalId) {
    Instant now = Instant.now(clock);
    store.ensureReminder(goalId, now);
    store.scheduleReminder(goalId, now);
  }

  @Transactional
  public GoalReminder setActivity(
      UUID userId, UUID goalId, boolean enabled, @Nullable Integer remindAfterDays) {
    UUID owner =
        store.findGoalOwner(goalId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
    if (!owner.equals(userId)) {
      throw new ApiException(ErrorCode.FORBIDDEN);
    }

    int days =
        remindAfterDays == null ? settings(userId).defaultRemindAfterDays() : remindAfterDays;
    return store.upsertReminder(goalId, userId, enabled, days, Instant.now(clock));
  }
}
