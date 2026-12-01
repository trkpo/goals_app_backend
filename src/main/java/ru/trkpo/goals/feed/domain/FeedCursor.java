package ru.trkpo.goals.feed.domain;

import java.time.Instant;
import java.util.UUID;

public record FeedCursor(String sort, long popularity, Instant publishedAt, UUID id) {}
