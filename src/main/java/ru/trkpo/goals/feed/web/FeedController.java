package ru.trkpo.goals.feed.web;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.trkpo.goals.common.error.ApiException;
import ru.trkpo.goals.common.error.ErrorCode;
import ru.trkpo.goals.feed.domain.FeedAuthor;
import ru.trkpo.goals.feed.domain.FeedItem;
import ru.trkpo.goals.feed.domain.FeedPage;
import ru.trkpo.goals.feed.domain.FeedReactions;
import ru.trkpo.goals.feed.service.FeedService;
import ru.trkpo.goals.identity.web.AuthenticationWebConfiguration;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

@RestController
@RequestMapping("/api/v1/feed")
class FeedController {

  private static final Set<String> SORTS = Set.of("popular", "newest", "oldest");

  private final FeedService feed;

  FeedController(FeedService feed) {
    this.feed = feed;
  }

  @GetMapping
  FeedPageResponse list(
      @RequestAttribute(name = AuthenticationWebConfiguration.AUTHENTICATED_USER, required = false)
          @Nullable UUID viewerId,
      @RequestParam(defaultValue = "popular") String sort,
      @RequestParam(required = false) @Nullable String result,
      @RequestParam(defaultValue = "20") int limit,
      @RequestParam(required = false) @Nullable String cursor) {
    if (!SORTS.contains(sort)) {
      throw new ApiException(ErrorCode.INVALID_SORT, "sort");
    }
    FeedService.validateResult(result);
    if (limit < 1 || limit > 100) {
      throw new ApiException(ErrorCode.INVALID_REQUEST, "limit");
    }
    return FeedPageResponse.from(feed.list(sort, result, limit, cursor, viewerId));
  }

  @JsonNaming(SnakeCaseStrategy.class)
  record FeedPageResponse(List<FeedItemResponse> items, @Nullable String nextCursor) {

    static FeedPageResponse from(FeedPage page) {
      return new FeedPageResponse(
          page.items().stream().map(FeedItemResponse::from).toList(), page.nextCursor());
    }
  }

  @JsonNaming(SnakeCaseStrategy.class)
  record FeedItemResponse(
      UUID publicationId,
      FeedAuthorResponse author,
      Instant publishedAt,
      String title,
      @Nullable String text,
      String expectedResult,
      String result,
      int selfScore,
      FeedReactionsResponse reactions,
      long reactionsTotal,
      @Nullable String myReaction) {

    static FeedItemResponse from(FeedItem item) {
      return new FeedItemResponse(
          item.publicationId(),
          FeedAuthorResponse.from(item.author()),
          item.publishedAt(),
          item.title(),
          item.text(),
          item.expectedResult(),
          item.result(),
          item.selfScore(),
          FeedReactionsResponse.from(item.reactions()),
          item.reactionsTotal(),
          item.myReaction());
    }
  }

  @JsonNaming(SnakeCaseStrategy.class)
  record FeedAuthorResponse(UUID userId, String nickname, @Nullable String avatarId) {

    static FeedAuthorResponse from(FeedAuthor author) {
      return new FeedAuthorResponse(author.userId(), author.nickname(), author.avatarId());
    }
  }

  @JsonNaming(SnakeCaseStrategy.class)
  record FeedReactionsResponse(long support, long energy) {

    static FeedReactionsResponse from(FeedReactions reactions) {
      return new FeedReactionsResponse(reactions.support(), reactions.energy());
    }
  }
}
