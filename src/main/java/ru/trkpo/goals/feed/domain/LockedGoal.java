package ru.trkpo.goals.feed.domain;

import java.util.UUID;

public record LockedGoal(UUID id, String status, String expectedResult, boolean hasReflection) {}
