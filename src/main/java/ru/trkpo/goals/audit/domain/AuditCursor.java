package ru.trkpo.goals.audit.domain;

import java.time.Instant;
import java.util.UUID;

/** Ключ курсора журнала: пара (occurred_at, id), порядок от новых событий к старым. */
public record AuditCursor(Instant occurredAt, UUID id) {}
