package ru.trkpo.goals.feed.service;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.trkpo.goals.common.error.ApiException;
import ru.trkpo.goals.common.error.ErrorCode;
import ru.trkpo.goals.feed.domain.FeedItem;
import ru.trkpo.goals.feed.domain.FeedPage;
import ru.trkpo.goals.feed.persistence.FeedStore;

@Service
public class FeedService {

  static final Set<String> RESULTS = Set.of("came_true", "partially", "failed");

  private final FeedStore store;

  public FeedService(FeedStore store) {
    this.store = store;
  }

  @Transactional(readOnly = true)
  public FeedPage list(
      String sort,
      @Nullable String result,
      int limit,
      @Nullable String cursor,
      @Nullable UUID viewerId) {
    var decoded = FeedCursorCodec.decode(cursor, sort);
    var rows = store.findPage(sort, viewerId, decoded, limit + 1);
    boolean hasMore = rows.size() > limit;
    var page = hasMore ? rows.subList(0, limit) : rows;
    String nextCursor = null;

    if (hasMore && !page.isEmpty()) {
      FeedItem last = page.get(page.size() - 1);
      nextCursor =
          FeedCursorCodec.encode(
              sort,
              "popular".equals(sort) ? last.reactionsTotal() : 0,
              last.publishedAt(),
              last.publicationId());
    }

    List<FeedItem> items =
        result == null
            ? List.copyOf(page)
            : page.stream().filter(item -> result.equals(item.result())).toList();

    return new FeedPage(items, nextCursor);
  }

  public static void validateResult(@Nullable String result) {
    if (result != null && !RESULTS.contains(result)) {
      throw new ApiException(ErrorCode.INVALID_RESULT, "result");
    }
  }
}
