package ru.trkpo.goals.feed.web;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.trkpo.goals.common.error.ApiException;
import ru.trkpo.goals.common.error.ErrorCode;
import ru.trkpo.goals.common.idempotency.Idempotency;
import ru.trkpo.goals.feed.domain.FeedPublication;
import ru.trkpo.goals.feed.service.FeedPublicationService;
import ru.trkpo.goals.identity.web.AuthenticationWebConfiguration;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;
import tools.jackson.databind.json.JsonMapper;

@RestController
@RequestMapping("/api/v1/feed/publications")
class FeedPublicationController {

  private static final Set<String> VISIBILITIES = Set.of("visible", "hidden");

  private final FeedPublicationService publications;
  private final Idempotency idempotency;
  private final JsonMapper json;

  FeedPublicationController(
      FeedPublicationService publications, Idempotency idempotency, JsonMapper json) {
    this.publications = publications;
    this.idempotency = idempotency;
    this.json = json;
  }

  @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<byte[]> create(
      @RequestAttribute(AuthenticationWebConfiguration.AUTHENTICATED_USER) UUID userId,
      @RequestBody(required = false) byte[] body,
      HttpServletRequest request) {
    return idempotency.executeHttp(
        userId,
        request,
        "/api/v1/feed/publications",
        body,
        () -> {
          var publication = publications.create(userId, readGoalId(body));
          return ResponseEntity.status(HttpStatus.CREATED)
              .body(PublicationResponse.from(publication));
        });
  }

  @PatchMapping(path = "/{publicationId}", consumes = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<byte[]> updateVisibility(
      @PathVariable UUID publicationId,
      @RequestAttribute(AuthenticationWebConfiguration.AUTHENTICATED_USER) UUID userId,
      @RequestBody(required = false) byte[] body,
      HttpServletRequest request) {
    return idempotency.executeHttp(
        userId,
        request,
        "/api/v1/feed/publications/" + publicationId,
        body,
        () -> {
          var publication =
              publications.updateVisibility(userId, publicationId, readVisibility(body));
          return ResponseEntity.ok().body(PublicationResponse.from(publication));
        });
  }

  @DeleteMapping("/{publicationId}")
  ResponseEntity<byte[]> delete(
      @PathVariable UUID publicationId,
      @RequestAttribute(AuthenticationWebConfiguration.AUTHENTICATED_USER) UUID userId,
      HttpServletRequest request) {
    return idempotency.executeHttp(
        userId,
        request,
        "/api/v1/feed/publications/" + publicationId,
        null,
        () -> {
          publications.delete(userId, publicationId);
          return ResponseEntity.noContent().build();
        });
  }

  private UUID readGoalId(byte[] body) {
    if (body == null || body.length == 0) {
      throw new ApiException(ErrorCode.REQUIRED_FIELD, "goal_id");
    }
    try {
      var tree = json.readTree(body);
      if (tree == null || !tree.isObject()) {
        throw new ApiException(ErrorCode.INVALID_REQUEST);
      }
      var goalId = tree.get("goal_id");
      if (goalId == null || goalId.isNull()) {
        throw new ApiException(ErrorCode.REQUIRED_FIELD, "goal_id");
      }
      if (!goalId.isString()) {
        throw new ApiException(ErrorCode.INVALID_REQUEST, "goal_id");
      }
      return UUID.fromString(goalId.asString());
    } catch (ApiException exception) {
      throw exception;
    } catch (RuntimeException exception) {
      throw new ApiException(ErrorCode.INVALID_REQUEST, "goal_id");
    }
  }

  private String readVisibility(byte[] body) {
    if (body == null || body.length == 0) {
      throw new ApiException(ErrorCode.REQUIRED_FIELD, "visibility");
    }
    try {
      var tree = json.readTree(body);
      if (tree == null || !tree.isObject()) {
        throw new ApiException(ErrorCode.INVALID_REQUEST);
      }
      var visibility = tree.get("visibility");
      if (visibility == null || visibility.isNull()) {
        throw new ApiException(ErrorCode.REQUIRED_FIELD, "visibility");
      }
      if (!visibility.isString() || !VISIBILITIES.contains(visibility.asString())) {
        throw new ApiException(ErrorCode.INVALID_REQUEST, "visibility");
      }
      return visibility.asString();
    } catch (ApiException exception) {
      throw exception;
    } catch (RuntimeException exception) {
      throw new ApiException(ErrorCode.INVALID_REQUEST, "visibility");
    }
  }

  @JsonNaming(SnakeCaseStrategy.class)
  record PublicationResponse(
      UUID publicationId, UUID goalId, String status, String expectedResult) {

    static PublicationResponse from(FeedPublication publication) {
      return new PublicationResponse(
          publication.id(),
          publication.goalId(),
          publication.status(),
          publication.expectedResult());
    }
  }
}
