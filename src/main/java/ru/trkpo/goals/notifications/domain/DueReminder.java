package ru.trkpo.goals.notifications.domain;

import java.time.Instant;
import java.util.UUID;

public record DueReminder(
    UUID goalId,
    UUID userId,
    Instant scheduledAt,
    String title,
    String email,
    boolean emailDuplicateEnabled) {}
