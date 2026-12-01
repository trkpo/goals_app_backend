package ru.trkpo.goals.audit.domain;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Неизменяемая запись журнала операций (NF_Obs_1). {@code userId} может быть null. */
public record AuditEvent(
    UUID eventId,
    String entityType,
    UUID entityId,
    String operation,
    @Nullable UUID userId,
    Instant occurredAt,
    Map<String, Object> payload) {}
