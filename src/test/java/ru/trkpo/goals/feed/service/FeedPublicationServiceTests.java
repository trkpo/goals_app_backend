package ru.trkpo.goals.feed.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ru.trkpo.goals.feed.domain.FeedPublication;
import ru.trkpo.goals.feed.domain.LockedGoal;
import ru.trkpo.goals.feed.persistence.FeedPublicationStore;

class FeedPublicationServiceTests {

  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-02T12:00:00Z"), ZoneOffset.UTC);

  private final FeedPublicationStore store = mock(FeedPublicationStore.class);
  private final FeedChangeNotifier notifier = mock(FeedChangeNotifier.class);
  private final FeedPublicationService service = new FeedPublicationService(store, CLOCK, notifier);

  private final UUID userId = UUID.randomUUID();
  private final UUID goalId = UUID.randomUUID();
  private final UUID publicationId = UUID.randomUUID();

  @Test
  void createNotifiesFeedSubscribers() {
    when(store.lockGoal(goalId, userId))
        .thenReturn(Optional.of(new LockedGoal(goalId, "completed", "Result", true)));
    when(store.findByGoalId(goalId)).thenReturn(Optional.empty());
    when(store.insert(eq(goalId), eq(userId), any(), eq("Result")))
        .thenReturn(new FeedPublication(publicationId, goalId, "visible", "Result"));

    service.create(userId, goalId);

    verify(notifier).changedAfterCommit();
  }

  @Test
  void updateVisibilityNotifiesFeedSubscribers() {
    when(store.lockOwnedPublication(publicationId, userId))
        .thenReturn(Optional.of(new FeedPublication(publicationId, goalId, "visible", "Result")));

    service.updateVisibility(userId, publicationId, "hidden");

    verify(notifier).changedAfterCommit();
  }

  @Test
  void deleteNotifiesFeedSubscribers() {
    when(store.lockOwnedPublication(publicationId, userId))
        .thenReturn(Optional.of(new FeedPublication(publicationId, goalId, "visible", "Result")));

    service.delete(userId, publicationId);

    verify(notifier).changedAfterCommit();
  }
}
