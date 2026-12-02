package ru.trkpo.goals.feed.service;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ru.trkpo.goals.feed.domain.ReactionCounts;
import ru.trkpo.goals.feed.domain.ReactionState;
import ru.trkpo.goals.feed.persistence.FeedReactionStore;

class FeedReactionServiceTests {

  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-02T12:00:00Z"), ZoneOffset.UTC);

  private final FeedReactionStore store = mock(FeedReactionStore.class);
  private final FeedChangeNotifier notifier = mock(FeedChangeNotifier.class);
  private final FeedReactionService service = new FeedReactionService(store, CLOCK, notifier);

  private final UUID userId = UUID.randomUUID();
  private final UUID publicationId = UUID.randomUUID();

  @Test
  void setNotifiesFeedSubscribers() {
    when(store.lockPublication(publicationId)).thenReturn(Optional.of(UUID.randomUUID()));
    when(store.findReaction(publicationId, userId)).thenReturn(Optional.empty());
    when(store.state(publicationId, userId))
        .thenReturn(new ReactionState(publicationId, "support", new ReactionCounts(1, 0), 1));

    service.set(publicationId, userId, "support");

    verify(store).upsertReaction(publicationId, userId, "support", Instant.now(CLOCK));
    verify(notifier).changedAfterCommit();
  }

  @Test
  void deleteNotifiesFeedSubscribers() {
    when(store.lockPublication(publicationId)).thenReturn(Optional.of(UUID.randomUUID()));

    service.delete(publicationId, userId);

    verify(notifier).changedAfterCommit();
  }
}
