package ru.trkpo.goals.feed.domain;

import java.util.List;
import org.jspecify.annotations.Nullable;

public record FeedPage(List<FeedItem> items, @Nullable String nextCursor) {}
