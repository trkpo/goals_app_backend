package ru.trkpo.goals.feed.web;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.trkpo.goals.common.error.ApiException;
import ru.trkpo.goals.common.error.ErrorCode;
import ru.trkpo.goals.common.idempotency.Idempotency;
import ru.trkpo.goals.feed.domain.ReactionCounts;
import ru.trkpo.goals.feed.domain.ReactionState;
import ru.trkpo.goals.feed.service.FeedReactionService;
import ru.trkpo.goals.identity.web.AuthenticationWebConfiguration;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;
import tools.jackson.databind.json.JsonMapper;

@RestController
@RequestMapping("/api/v1/feed/publications/{publicationId}/reactions")
class FeedReactionController {

  private static final Set<String> REACTIONS = Set.of("support", "energy");

  private final FeedReactionService reactions;
  private final Idempotency idempotency;
  private final JsonMapper json;

  FeedReactionController(FeedReactionService reactions, Idempotency idempotency, JsonMapper json) {
    this.reactions = reactions;
    this.idempotency = idempotency;
    this.json = json;
  }

  @PutMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<byte[]> set(
      @PathVariable UUID publicationId,
      @RequestAttribute(AuthenticationWebConfiguration.AUTHENTICATED_USER) UUID userId,
      @RequestBody(required = false) byte[] body,
      HttpServletRequest request) {
    return idempotency.executeHttp(
        userId,
        request,
        "/api/v1/feed/publications/" + publicationId + "/reactions",
        body,
        () -> {
          var state = reactions.set(publicationId, userId, readReaction(body));
          return ResponseEntity.ok().body(ReactionStateResponse.from(state));
        });
  }

  @DeleteMapping
  ResponseEntity<byte[]> delete(
      @PathVariable UUID publicationId,
      @RequestAttribute(AuthenticationWebConfiguration.AUTHENTICATED_USER) UUID userId,
      HttpServletRequest request) {
    return idempotency.executeHttp(
        userId,
        request,
        "/api/v1/feed/publications/" + publicationId + "/reactions",
        null,
        () -> {
          reactions.delete(publicationId, userId);
          return ResponseEntity.noContent().build();
        });
  }

  private String readReaction(byte[] body) {
    if (body == null || body.length == 0) {
      throw new ApiException(ErrorCode.REQUIRED_FIELD, "reaction");
    }
    try {
      var tree = json.readTree(body);
      if (tree == null || !tree.isObject()) {
        throw new ApiException(ErrorCode.INVALID_REQUEST);
      }
      var reaction = tree.get("reaction");
      if (reaction == null || reaction.isNull()) {
        throw new ApiException(ErrorCode.REQUIRED_FIELD, "reaction");
      }
      if (!reaction.isString() || !REACTIONS.contains(reaction.asString())) {
        throw new ApiException(ErrorCode.INVALID_REACTION, "reaction");
      }
      return reaction.asString();
    } catch (ApiException exception) {
      throw exception;
    } catch (RuntimeException exception) {
      throw new ApiException(ErrorCode.INVALID_REQUEST, "reaction");
    }
  }

  @JsonNaming(SnakeCaseStrategy.class)
  record ReactionStateResponse(
      UUID publicationId,
      @Nullable String myReaction,
      ReactionCountsResponse reactions,
      long reactionsTotal) {

    static ReactionStateResponse from(ReactionState state) {
      return new ReactionStateResponse(
          state.publicationId(),
          state.myReaction(),
          ReactionCountsResponse.from(state.reactions()),
          state.reactionsTotal());
    }
  }

  @JsonNaming(SnakeCaseStrategy.class)
  record ReactionCountsResponse(long support, long energy) {

    static ReactionCountsResponse from(ReactionCounts counts) {
      return new ReactionCountsResponse(counts.support(), counts.energy());
    }
  }
}
