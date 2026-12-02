package ru.trkpo.goals.audit.service;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * Запись событий журнала операций (NF_Obs_1). Метод выполняется в транзакции вызывающего сервиса:
 * событие фиксируется вместе с изменением данных и исчезает при откате. Повтор запроса с {@code
 * Idempotency-Key}, который возвращает сохранённый ответ, тело операции не выполняет — дубликат
 * события не создаётся.
 *
 * <p>В {@code payload} передаются только необходимые поля: пароли, коды и токены в журнал не
 * попадают. Таблица {@code audit.events} неизменяема — UPDATE и DELETE блокирует триггер V5.
 */
@Service
public class AuditLog {

  /** Тип объекта журнала; значения совпадают с enum {@code audit.entity_type} в БД. */
  public enum EntityType {
    GOAL("goal"),
    POST("post"),
    PROFILE("profile"),
    SESSION("session");

    private final String dbValue;

    EntityType(String dbValue) {
      this.dbValue = dbValue;
    }

    public String dbValue() {
      return dbValue;
    }
  }

  /** Операция журнала; значения совпадают с enum {@code audit.operation_type} в БД. */
  public enum Operation {
    CREATE("create"),
    UPDATE("update"),
    DELETE("delete");

    private final String dbValue;

    Operation(String dbValue) {
      this.dbValue = dbValue;
    }

    public String dbValue() {
      return dbValue;
    }
  }

  private final JdbcClient db;
  private final JsonMapper json;
  private final Clock clock;

  public AuditLog(JdbcClient db, JsonMapper json, Clock clock) {
    this.db = db;
    this.json = json;
    this.clock = clock;
  }

  public void record(
      UUID userId,
      EntityType entityType,
      UUID entityId,
      Operation operation,
      Map<String, ?> payload) {
    db.sql(
            """
            insert into audit.events (entity_type, entity_id, operation, user_id, occurred_at, payload)
            values (cast(:entityType as audit.entity_type), :entityId,
                    cast(:operation as audit.operation_type), :userId, :occurredAt,
                    cast(:payload as jsonb))
            """)
        .param("entityType", entityType.dbValue())
        .param("entityId", entityId)
        .param("operation", operation.dbValue())
        .param("userId", userId)
        .param("occurredAt", OffsetDateTime.ofInstant(Instant.now(clock), ZoneOffset.UTC))
        .param("payload", json.writeValueAsString(payload == null ? Map.of() : payload))
        .update();
  }
}
