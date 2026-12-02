package ru.trkpo.goals.audit.web;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.trkpo.goals.audit.domain.AuditEvent;
import ru.trkpo.goals.audit.service.AuditQueryService;
import ru.trkpo.goals.common.error.ApiException;
import ru.trkpo.goals.common.error.ErrorCode;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Внутренний API журнала операций. Доступ только по {@code X-Service-Token} (проверяет
 * AuthenticationWebConfiguration); снаружи маршрут закрыт на edge.
 */
@RestController
@RequestMapping("/api/v1/audit")
class AuditController {

  private static final Set<String> ENTITY_TYPES = Set.of("goal", "post", "profile", "session");

  private final AuditQueryService audit;

  AuditController(AuditQueryService audit) {
    this.audit = audit;
  }

  @GetMapping("/events")
  AuditEventPageResponse events(
      @RequestParam(name = "user_id", required = false) String userId,
      @RequestParam(name = "entity_type", required = false) String entityType,
      @RequestParam(required = false) String from,
      @RequestParam(required = false) String to,
      @RequestParam(defaultValue = "20") int limit,
      @RequestParam(required = false) String cursor) {
    UUID user = parseUserId(userId);
    if (entityType != null && !ENTITY_TYPES.contains(entityType)) {
      throw new ApiException(ErrorCode.INVALID_REQUEST, "entity_type");
    }
    Instant fromAt = parseTimestamp(from, "from");
    Instant toAt = parseTimestamp(to, "to");
    if (limit < 1 || limit > 100) {
      throw new ApiException(ErrorCode.INVALID_REQUEST, "limit");
    }
    var page = audit.list(user, entityType, fromAt, toAt, limit, cursor);
    return new AuditEventPageResponse(
        page.items().stream().map(EventResponse::from).toList(), page.nextCursor());
  }

  private static UUID parseUserId(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      return UUID.fromString(value);
    } catch (IllegalArgumentException exception) {
      throw new ApiException(ErrorCode.INVALID_REQUEST, "user_id");
    }
  }

  private static Instant parseTimestamp(String value, String field) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      return OffsetDateTime.parse(value).toInstant();
    } catch (DateTimeParseException exception) {
      throw new ApiException(ErrorCode.INVALID_REQUEST, field);
    }
  }

  @JsonNaming(SnakeCaseStrategy.class)
  record EventResponse(
      UUID eventId,
      String entityType,
      UUID entityId,
      String operation,
      @Nullable UUID userId,
      Instant occurredAt,
      Map<String, Object> payload) {

    static EventResponse from(AuditEvent event) {
      return new EventResponse(
          event.eventId(),
          event.entityType(),
          event.entityId(),
          event.operation(),
          event.userId(),
          event.occurredAt(),
          event.payload());
    }
  }

  @JsonNaming(SnakeCaseStrategy.class)
  record AuditEventPageResponse(List<EventResponse> items, @Nullable String nextCursor) {}
}
