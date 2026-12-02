package ru.trkpo.goals.notifications.persistence;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import ru.trkpo.goals.notifications.domain.NotificationCursor;
import ru.trkpo.goals.notifications.domain.NotificationItem;

@Repository
public class NotificationListStore {

  private final JdbcClient db;

  public NotificationListStore(JdbcClient db) {
    this.db = db;
  }

  public List<NotificationItem> findPage(
      UUID userId, @Nullable NotificationCursor cursor, int limit) {
    StringBuilder sql =
        new StringBuilder(
            """
            select id, goal_id, scheduled_at, delivered_at, email_status::text as email_status
            from notifications.notifications
            where user_id = :userId
            """);
    if (cursor != null) {
      sql.append(
          """
           and (scheduled_at < :cursorScheduledAt
                or (scheduled_at = :cursorScheduledAt and id < :cursorId))
          """);
    }
    sql.append(
        """
         order by scheduled_at desc, id desc
         limit :limit
        """);

    var spec = db.sql(sql.toString()).param("userId", userId).param("limit", limit);
    if (cursor != null) {
      spec =
          spec.param(
                  "cursorScheduledAt",
                  OffsetDateTime.ofInstant(cursor.scheduledAt(), java.time.ZoneOffset.UTC))
              .param("cursorId", cursor.id());
    }
    return spec.query(
            (rs, row) ->
                new NotificationItem(
                    rs.getObject("id", UUID.class),
                    rs.getObject("goal_id", UUID.class),
                    rs.getObject("scheduled_at", OffsetDateTime.class).toInstant(),
                    toInstant(rs.getObject("delivered_at", OffsetDateTime.class)),
                    rs.getString("email_status")))
        .list();
  }

  private static java.time.Instant toInstant(OffsetDateTime value) {
    return value == null ? null : value.toInstant();
  }
}
