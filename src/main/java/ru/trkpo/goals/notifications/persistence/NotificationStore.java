package ru.trkpo.goals.notifications.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import ru.trkpo.goals.notifications.domain.GoalReminder;
import ru.trkpo.goals.notifications.domain.NotificationSettings;

@Repository
public class NotificationStore {

  private final JdbcClient db;

  public NotificationStore(JdbcClient db) {
    this.db = db;
  }

  public void ensureSettings(UUID userId) {
    db.sql(
            """
            insert into notifications.settings (user_id)
            values (:userId)
            on conflict (user_id) do nothing
            """)
        .param("userId", userId)
        .update();
  }

  public NotificationSettings findSettings(UUID userId) {
    return db.sql(
            """
            select email_duplicate_enabled, default_remind_after_days
            from notifications.settings
            where user_id = :userId
            """)
        .param("userId", userId)
        .query(
            (rs, row) ->
                new NotificationSettings(
                    rs.getBoolean("email_duplicate_enabled"),
                    rs.getInt("default_remind_after_days")))
        .single();
  }

  public NotificationSettings updateSettings(
      UUID userId,
      Boolean emailDuplicateEnabled,
      Integer defaultRemindAfterDays,
      Instant updatedAt) {
    ensureSettings(userId);
    db.sql(
            """
            update notifications.settings
            set email_duplicate_enabled =
                    coalesce(cast(:emailDuplicateEnabled as boolean), email_duplicate_enabled),
                default_remind_after_days =
                    coalesce(cast(:defaultRemindAfterDays as smallint), default_remind_after_days),
                version = version + 1,
                updated_at = cast(:updatedAt as timestamptz)
            where user_id = :userId
            """)
        .param("userId", userId)
        .param("emailDuplicateEnabled", emailDuplicateEnabled)
        .param("defaultRemindAfterDays", defaultRemindAfterDays)
        .param("updatedAt", OffsetDateTime.ofInstant(updatedAt, ZoneOffset.UTC))
        .update();
    return findSettings(userId);
  }

  public Optional<UUID> findGoalOwner(UUID goalId) {
    return db.sql("select user_id from goals.goals where id = :goalId")
        .param("goalId", goalId)
        .query(UUID.class)
        .optional();
  }

  public GoalReminder upsertReminder(
      UUID goalId, UUID userId, boolean enabled, int remindAfterDays, Instant updatedAt) {
    db.sql(
            """
            insert into notifications.reminders
                (goal_id, user_id, enabled, remind_after_days, scheduled_at, updated_at)
            select
                :goalId, :userId, :enabled, cast(:days as smallint),
                case when :enabled and g.status = 'active'
                     then g.created_at + (:days * interval '1 day')
                     else null end,
                cast(:updatedAt as timestamptz)
            from goals.goals g
            where g.id = :goalId
            on conflict (goal_id) do update set
                enabled = excluded.enabled,
                remind_after_days = excluded.remind_after_days,
                scheduled_at = excluded.scheduled_at,
                version = notifications.reminders.version + 1,
                updated_at = excluded.updated_at
            """)
        .param("goalId", goalId)
        .param("userId", userId)
        .param("enabled", enabled)
        .param("days", remindAfterDays)
        .param("updatedAt", OffsetDateTime.ofInstant(updatedAt, ZoneOffset.UTC))
        .update();
    return new GoalReminder(goalId, enabled, remindAfterDays, null);
  }

  public void ensureReminder(UUID goalId, Instant now) {
    db.sql(
            """
            insert into notifications.reminders
                (goal_id, user_id, enabled, remind_after_days, scheduled_at, updated_at)
            select g.id, g.user_id, true, null, null, cast(:now as timestamptz)
            from goals.goals g
            where g.id = :goalId
            on conflict (goal_id) do nothing
            """)
        .param("goalId", goalId)
        .param("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
        .update();
  }

  public void scheduleReminder(UUID goalId, Instant now) {
    db.sql(
            """
            update notifications.reminders r
            set scheduled_at =
                    g.created_at
                        + (coalesce(r.remind_after_days, s.default_remind_after_days, 1)
                           * interval '1 day'),
                version = r.version + 1,
                updated_at = cast(:now as timestamptz)
            from goals.goals g
            left join notifications.settings s on s.user_id = g.user_id
            where r.goal_id = :goalId
              and g.id = r.goal_id
              and r.enabled = true
              and g.status = 'active'
            """)
        .param("goalId", goalId)
        .param("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
        .update();
  }
}
