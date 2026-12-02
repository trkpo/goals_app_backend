package ru.trkpo.goals.profiles.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

public record OwnProfile(
    UUID userId,
    String nickname,
    String email,
    @Nullable String avatarId,
    Instant registeredAt,
    int goalsCreated,
    int resultsPublished,
    BigDecimal averageSelfScore,
    long version) {}
