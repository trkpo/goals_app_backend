package ru.trkpo.goals.profiles.domain;

import java.time.Instant;

/** Результат удаления учётной записи: когда она удалена и когда лента должна быть очищена. */
public record AccountDeletion(Instant deletedAt, Instant feedCleanupDeadline) {}
