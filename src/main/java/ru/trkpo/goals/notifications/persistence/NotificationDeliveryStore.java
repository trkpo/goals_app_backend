package ru.trkpo.goals.notifications.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import ru.trkpo.goals.notifications.domain.DueReminder;

@Repository
public class NotificationDeliveryStore {

  private final JdbcClient db;

  public NotificationDeliveryStore(JdbcClient db) {
    this.db = db;
  }

  public List<DueReminder> lockDue(int limit) {
    return db.sql(
            """
            select r.goal_id, r.user_id, r.scheduled_at, g.title, u.email,
                   coalesce(s.email_duplicate_enabled, false) as email_duplicate_enabled
            from notifications.reminders r
            join goals.goals g on g.id = r.goal_id
            join identity.users u on u.id = r.user_id
            left join notifications.settings s on s.user_id = r.user_id
            where r.enabled = true
              and r.scheduled_at is not null
              and r.scheduled_at <= clock_timestamp()
              and g.status = 'active'
              and u.deleted_at is null
            order by r.scheduled_at, r.id
            limit :limit
            for update of r skip locked
            """)
        .param("limit", limit)
        .query(
            (rs, row) ->
                new DueReminder(
                    rs.getObject("goal_id", UUID.class),
                    rs.getObject("user_id", UUID.class),
                    rs.getObject("scheduled_at", OffsetDateTime.class).toInstant(),
                    rs.getString("title"),
                    rs.getString("email"),
                    rs.getBoolean("email_duplicate_enabled")))
        .list();
  }

  public boolean notificationExists(UUID goalId) {
    return db.sql(
            "select exists(select 1 from notifications.notifications where goal_id = :goalId)")
        .param("goalId", goalId)
        .query(Boolean.class)
        .single();
  }

  public void insertNotification(
      UUID goalId, UUID userId, Instant scheduledAt, Instant deliveredAt, String emailStatus) {
    db.sql(
            """
            insert into notifications.notifications
                (goal_id, user_id, scheduled_at, delivered_at, email_status)
            values (:goalId, :userId, cast(:scheduledAt as timestamptz),
                    cast(:deliveredAt as timestamptz),
                    cast(:emailStatus as notifications.email_delivery_status))
            on conflict (goal_id) do nothing
            """)
        .param("goalId", goalId)
        .param("userId", userId)
        .param("scheduledAt", OffsetDateTime.ofInstant(scheduledAt, ZoneOffset.UTC))
        .param("deliveredAt", OffsetDateTime.ofInstant(deliveredAt, ZoneOffset.UTC))
        .param("emailStatus", emailStatus)
        .update();
  }

  public void updateEmailStatus(UUID goalId, String status, Instant updatedAt) {
    db.sql(
            """
            update notifications.notifications
            set email_status = cast(:status as notifications.email_delivery_status),
                version = version + 1,
                updated_at = cast(:updatedAt as timestamptz)
            where goal_id = :goalId
            """)
        .param("goalId", goalId)
        .param("status", status)
        .param("updatedAt", OffsetDateTime.ofInstant(updatedAt, ZoneOffset.UTC))
        .update();
  }

  public void disableReminder(UUID goalId, Instant updatedAt) {
    db.sql(
            """
            update notifications.reminders
            set enabled = false,
                scheduled_at = null,
                version = version + 1,
                updated_at = cast(:updatedAt as timestamptz)
            where goal_id = :goalId
            """)
        .param("goalId", goalId)
        .param("updatedAt", OffsetDateTime.ofInstant(updatedAt, ZoneOffset.UTC))
        .update();
  }
}
