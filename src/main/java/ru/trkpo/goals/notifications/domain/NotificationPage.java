package ru.trkpo.goals.notifications.domain;

import java.util.List;
import org.jspecify.annotations.Nullable;

public record NotificationPage(List<NotificationItem> items, @Nullable String nextCursor) {}
