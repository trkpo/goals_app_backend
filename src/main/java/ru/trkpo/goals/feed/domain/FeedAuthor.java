package ru.trkpo.goals.feed.domain;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

public record FeedAuthor(UUID userId, String nickname, @Nullable String avatarId) {}
