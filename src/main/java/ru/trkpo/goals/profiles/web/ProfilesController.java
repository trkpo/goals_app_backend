package ru.trkpo.goals.profiles.web;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.trkpo.goals.common.error.ApiException;
import ru.trkpo.goals.common.error.ErrorCode;
import ru.trkpo.goals.common.idempotency.Idempotency;
import ru.trkpo.goals.identity.service.Sessions;
import ru.trkpo.goals.identity.web.AuthenticationWebConfiguration;
import ru.trkpo.goals.profiles.domain.AccountDeletion;
import ru.trkpo.goals.profiles.domain.PublicProfile;
import ru.trkpo.goals.profiles.service.ProfilesService;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;
import tools.jackson.databind.json.JsonMapper;

@RestController
@RequestMapping("/api/v1/profiles")
class ProfilesController {

  private final ProfilesService profiles;
  private final Idempotency idempotency;
  private final JsonMapper json;
  private final Sessions sessions;

  ProfilesController(
      ProfilesService profiles, Idempotency idempotency, JsonMapper json, Sessions sessions) {
    this.profiles = profiles;
    this.idempotency = idempotency;
    this.json = json;
    this.sessions = sessions;
  }

  @DeleteMapping("/me")
  ResponseEntity<byte[]> deleteMe(
      @RequestAttribute(AuthenticationWebConfiguration.AUTHENTICATED_USER) UUID userId,
      @RequestAttribute(
              name = AuthenticationWebConfiguration.AUTHENTICATED_SESSION,
              required = false)
          UUID sessionId,
      @RequestBody(required = false) byte[] body,
      HttpServletRequest request) {
    return idempotency.executeHttp(
        userId,
        request,
        "/api/v1/profiles/me",
        body,
        () -> {
          sessions.requireActive(userId, sessionId);
          validateDelete(readDelete(body));
          var deletion = profiles.deleteAccount(userId);
          return ResponseEntity.accepted().body(DeleteAccountResponse.from(deletion));
        });
  }

  @GetMapping("/{userId}")
  PublicProfileResponse get(@PathVariable UUID userId) {
    return PublicProfileResponse.from(profiles.getPublicProfile(userId));
  }

  private DeleteProfileRequest readDelete(byte[] body) {
    if (body == null || body.length == 0 || new String(body, StandardCharsets.UTF_8).isBlank()) {
      throw new ApiException(ErrorCode.CONFIRM_REQUIRED);
    }
    try {
      var tree = json.readTree(body);
      if (tree == null || tree.isMissingNode() || !tree.isObject()) {
        throw new ApiException(ErrorCode.INVALID_REQUEST);
      }
      var confirm = tree.get("confirm");
      if (confirm != null && !confirm.isBoolean() && !confirm.isNull()) {
        throw new ApiException(ErrorCode.INVALID_REQUEST, "confirm");
      }
      return json.readValue(body, DeleteProfileRequest.class);
    } catch (ApiException exception) {
      throw exception;
    } catch (RuntimeException exception) {
      throw new ApiException(ErrorCode.INVALID_REQUEST);
    }
  }

  private static void validateDelete(DeleteProfileRequest input) {
    if (!Boolean.TRUE.equals(input.confirm())) {
      throw new ApiException(ErrorCode.CONFIRM_REQUIRED);
    }
  }

  @JsonNaming(SnakeCaseStrategy.class)
  record DeleteProfileRequest(Boolean confirm) {}

  @JsonNaming(SnakeCaseStrategy.class)
  record DeleteAccountResponse(Instant deletedAt, Instant feedCleanupDeadline) {
    static DeleteAccountResponse from(AccountDeletion deletion) {
      return new DeleteAccountResponse(deletion.deletedAt(), deletion.feedCleanupDeadline());
    }
  }

  @JsonNaming(SnakeCaseStrategy.class)
  record PublicProfileResponse(
      UUID userId,
      String nickname,
      @Nullable String avatarId,
      Instant registeredAt,
      PublicStats stats) {

    static PublicProfileResponse from(PublicProfile profile) {
      return new PublicProfileResponse(
          profile.userId(),
          profile.nickname(),
          profile.avatarId(),
          profile.registeredAt(),
          new PublicStats(profile.goalsCreated(), profile.resultsPublished()));
    }
  }

  @JsonNaming(SnakeCaseStrategy.class)
  record PublicStats(int goalsCreated, int resultsPublished) {}
}
