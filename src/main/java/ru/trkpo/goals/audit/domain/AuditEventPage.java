package ru.trkpo.goals.audit.domain;

import java.util.List;
import org.jspecify.annotations.Nullable;

/** Страница журнала: {@code nextCursor} равен null, когда страниц больше нет. */
public record AuditEventPage(List<AuditEvent> items, @Nullable String nextCursor) {}
