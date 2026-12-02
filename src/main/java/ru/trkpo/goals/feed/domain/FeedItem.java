package ru.trkpo.goals.feed.domain;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

public record FeedItem(
    UUID publicationId,
    FeedAuthor author,
    Instant publishedAt,
    String title,
    @Nullable String text,
    String expectedResult,
    String result,
    int selfScore,
    FeedReactions reactions,
    long reactionsTotal,
    @Nullable String myReaction) {}
