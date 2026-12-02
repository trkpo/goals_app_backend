package ru.trkpo.goals.feed.service;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.trkpo.goals.common.error.ApiException;
import ru.trkpo.goals.common.error.ErrorCode;
import ru.trkpo.goals.feed.domain.ReactionState;
import ru.trkpo.goals.feed.persistence.FeedReactionStore;

@Service
public class FeedReactionService {

  private final FeedReactionStore store;
  private final Clock clock;
  private final FeedChangeNotifier feedChanges;

  public FeedReactionService(FeedReactionStore store, Clock clock, FeedChangeNotifier feedChanges) {
    this.store = store;
    this.clock = clock;
    this.feedChanges = feedChanges;
  }

  @Transactional
  public ReactionState set(UUID publicationId, UUID userId, String reaction) {
    UUID authorId =
        store
            .lockPublication(publicationId)
            .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));

    if (authorId.equals(userId)) {
      throw new ApiException(ErrorCode.CANNOT_REACT_TO_OWN);
    }

    var existing = store.findReaction(publicationId, userId);
    if (existing.filter(reaction::equals).isPresent()) {
      store.deleteReaction(publicationId, userId);
    } else {
      store.upsertReaction(publicationId, userId, reaction, Instant.now(clock));
    }

    feedChanges.changedAfterCommit();
    return store.state(publicationId, userId);
  }

  @Transactional
  public void delete(UUID publicationId, UUID userId) {
    store.lockPublication(publicationId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
    store.deleteReaction(publicationId, userId);
    feedChanges.changedAfterCommit();
  }
}
