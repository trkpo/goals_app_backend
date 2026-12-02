package ru.trkpo.goals.audit.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import ru.trkpo.goals.audit.domain.AuditCursor;
import ru.trkpo.goals.audit.domain.AuditEvent;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Чтение журнала audit. Записи только добавляются, изменение и удаление блокирует триггер V5. */
@Repository
public class AuditStore {

  private static final TypeReference<Map<String, Object>> PAYLOAD = new TypeReference<>() {};

  private final JdbcClient db;
  private final JsonMapper json;

  public AuditStore(JdbcClient db, JsonMapper json) {
    this.db = db;
    this.json = json;
  }

  /**
   * Страница событий в порядке {@code occurred_at DESC, id DESC}. Курсор — строгое «меньше» по той
   * же паре, поэтому совпадающие временные метки не дают пропусков и дублей между страницами.
   */
  public List<AuditEvent> findPage(
      @Nullable UUID userId,
      @Nullable String entityType,
      @Nullable Instant from,
      @Nullable Instant to,
      @Nullable AuditCursor cursor,
      int limit) {
    var sql =
        new StringBuilder(
            """
            select id, entity_type, entity_id, operation, user_id, occurred_at, payload
            from audit.events
            where true
            """);
    var params = new ArrayList<Param>();
    if (userId != null) {
      sql.append(" and user_id = :userId");
      params.add(new Param("userId", userId));
    }
    if (entityType != null) {
      sql.append(" and entity_type = cast(:entityType as audit.entity_type)");
      params.add(new Param("entityType", entityType));
    }
    if (from != null) {
      sql.append(" and occurred_at >= :fromAt");
      params.add(new Param("fromAt", OffsetDateTime.ofInstant(from, ZoneOffset.UTC)));
    }
    if (to != null) {
      sql.append(" and occurred_at <= :toAt");
      params.add(new Param("toAt", OffsetDateTime.ofInstant(to, ZoneOffset.UTC)));
    }
    if (cursor != null) {
      sql.append(" and (occurred_at, id) < (:cursorAt, :cursorId)");
      params.add(
          new Param("cursorAt", OffsetDateTime.ofInstant(cursor.occurredAt(), ZoneOffset.UTC)));
      params.add(new Param("cursorId", cursor.id()));
    }
    sql.append(" order by occurred_at desc, id desc limit :limit");
    params.add(new Param("limit", limit));

    var spec = db.sql(sql.toString());
    for (var param : params) {
      spec = spec.param(param.name(), param.value());
    }
    return spec.query(
            (rs, row) ->
                new AuditEvent(
                    rs.getObject("id", UUID.class),
                    rs.getString("entity_type"),
                    rs.getObject("entity_id", UUID.class),
                    rs.getString("operation"),
                    rs.getObject("user_id", UUID.class),
                    rs.getObject("occurred_at", OffsetDateTime.class).toInstant(),
                    json.readValue(rs.getString("payload"), PAYLOAD)))
        .list();
  }

  private record Param(String name, Object value) {}
}
