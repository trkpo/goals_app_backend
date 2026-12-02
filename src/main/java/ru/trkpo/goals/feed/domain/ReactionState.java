package ru.trkpo.goals.feed.domain;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

public record ReactionState(
    UUID publicationId,
    @Nullable String myReaction,
    ReactionCounts reactions,
    long reactionsTotal) {}
