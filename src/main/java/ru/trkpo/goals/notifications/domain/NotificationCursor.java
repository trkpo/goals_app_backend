package ru.trkpo.goals.notifications.domain;

import java.time.Instant;
import java.util.UUID;

public record NotificationCursor(Instant scheduledAt, UUID id) {}
