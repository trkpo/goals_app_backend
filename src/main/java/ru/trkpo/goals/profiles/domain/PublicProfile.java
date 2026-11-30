package ru.trkpo.goals.profiles.domain;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

public record PublicProfile(
    UUID userId,
    String nickname,
    @Nullable String avatarId,
    Instant registeredAt,
    int goalsCreated,
    int resultsPublished) {}
