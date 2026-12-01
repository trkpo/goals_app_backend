package ru.trkpo.goals.notifications.domain;

public record NotificationSettings(boolean emailDuplicateEnabled, int defaultRemindAfterDays) {}
