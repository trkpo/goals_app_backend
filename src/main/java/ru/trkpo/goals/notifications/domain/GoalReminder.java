package ru.trkpo.goals.notifications.domain;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

public record GoalReminder(
    UUID goalId,
    boolean enabled,
    @Nullable Integer remindAfterDays,
    @Nullable Instant scheduledAt) {}
