package ru.trkpo.goals.notifications.domain;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

public record NotificationItem(
    UUID notificationId,
    UUID goalId,
    Instant scheduledAt,
    @Nullable Instant deliveredAt,
    String emailStatus) {}
