package ru.trkpo.goals.feed.service;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.trkpo.goals.common.error.ApiException;
import ru.trkpo.goals.common.error.ErrorCode;
import ru.trkpo.goals.feed.domain.FeedPublication;
import ru.trkpo.goals.feed.persistence.FeedPublicationStore;

@Service
public class FeedPublicationService {

  private final FeedPublicationStore store;
  private final Clock clock;
  private final FeedChangeNotifier feedChanges;

  public FeedPublicationService(
      FeedPublicationStore store, Clock clock, FeedChangeNotifier feedChanges) {
    this.store = store;
    this.clock = clock;
    this.feedChanges = feedChanges;
  }

  @Transactional
  public FeedPublication create(UUID userId, UUID goalId) {
    var goal =
        store.lockGoal(goalId, userId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));

    if (!"completed".equals(goal.status())) {
      throw new ApiException(ErrorCode.DRAFT_NOT_PUBLISHABLE);
    }
    if (!goal.hasReflection()) {
      throw new ApiException(ErrorCode.REFLECTION_REQUIRED);
    }
    if (store.findByGoalId(goalId).isPresent()) {
      throw new ApiException(ErrorCode.ALREADY_PUBLISHED);
    }

    var publication = store.insert(goalId, userId, Instant.now(clock), goal.expectedResult());
    feedChanges.changedAfterCommit();
    return publication;
  }

  @Transactional
  public FeedPublication updateVisibility(UUID userId, UUID publicationId, String visibility) {
    var publication =
        store
            .lockOwnedPublication(publicationId, userId)
            .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));

    store.updateVisibility(publicationId, visibility, Instant.now(clock));
    feedChanges.changedAfterCommit();
    return new FeedPublication(
        publication.id(), publication.goalId(), visibility, publication.expectedResult());
  }

  @Transactional
  public void delete(UUID userId, UUID publicationId) {
    store
        .lockOwnedPublication(publicationId, userId)
        .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));

    store.insertDeletionSignal(publicationId);
    store.delete(publicationId);
    feedChanges.changedAfterCommit();
  }
}
