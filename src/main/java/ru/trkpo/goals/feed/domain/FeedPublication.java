package ru.trkpo.goals.feed.domain;

import java.util.UUID;

public record FeedPublication(UUID id, UUID goalId, String status, String expectedResult) {}
