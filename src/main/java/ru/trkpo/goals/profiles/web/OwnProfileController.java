package ru.trkpo.goals.profiles.web;

import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.trkpo.goals.common.error.ApiException;
import ru.trkpo.goals.common.error.ErrorCode;
import ru.trkpo.goals.common.error.ErrorResponse;
import ru.trkpo.goals.common.idempotency.Idempotency;
import ru.trkpo.goals.common.web.RequestId;
import ru.trkpo.goals.identity.web.AuthenticationWebConfiguration;
import ru.trkpo.goals.profiles.domain.OwnProfile;
import ru.trkpo.goals.profiles.service.OwnProfiles;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;
import tools.jackson.databind.json.JsonMapper;

@RestController
@RequestMapping(OwnProfileController.PATH)
class OwnProfileController {

  static final String PATH = "/api/v1/profiles/me";
  private static final String USER_ATTRIBUTE = AuthenticationWebConfiguration.AUTHENTICATED_USER;

  private final OwnProfiles profiles;
  private final Idempotency idempotency;
  private final JsonMapper json;

  OwnProfileController(OwnProfiles profiles, Idempotency idempotency, JsonMapper json) {
    this.profiles = profiles;
    this.idempotency = idempotency;
    this.json = json;
  }

  @GetMapping
  ResponseEntity<ProfileResponse> get(@RequestAttribute(USER_ATTRIBUTE) UUID userId) {
    return response(profiles.get(userId));
  }

  @PatchMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<byte[]> update(
      @RequestAttribute(USER_ATTRIBUTE) UUID userId,
      @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @RequestBody byte[] body,
      HttpServletRequest request) {
    return idempotency.executeHttp(
        userId,
        request,
        PATH,
        body,
        () -> {
          long version = expectedVersion(ifMatch);
          JsonNode input = readObject(body);
          if (!input.has("nickname") && !input.has("avatar_id") && !input.has("email")) {
            throw new ApiException(ErrorCode.INVALID_REQUEST);
          }
          var outcome =
              profiles.update(
                  userId,
                  version,
                  readText(input, "nickname", ErrorCode.NICKNAME_INVALID, false),
                  readText(input, "avatar_id", ErrorCode.AVATAR_INVALID, true),
                  input.has("avatar_id"),
                  readText(input, "email", ErrorCode.INVALID_EMAIL, false));
          if (outcome.conflict()) {
            var code = ErrorCode.VERSION_CONFLICT;
            return ResponseEntity.status(code.status())
                .eTag(etag(outcome.profile().version()))
                .cacheControl(CacheControl.noStore())
                .body(
                    new ErrorResponse(
                        code.name(), code.defaultMessage(), null, RequestId.of(request)));
          }
          return response(outcome.profile());
        });
  }

  @PostMapping(path = "/email/confirm", consumes = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<ProfileResponse> confirmEmail(
      @RequestAttribute(USER_ATTRIBUTE) UUID userId, @RequestBody byte[] body) {
    var code = readObject(body).get("code");
    return response(
        profiles.confirmEmail(userId, code != null && code.isString() ? code.asString() : null));
  }

  private JsonNode readObject(byte[] body) {
    try {
      JsonNode input = json.readTree(body);
      if (input.isObject()) {
        return input;
      }
    } catch (JacksonException exception) {
      throw new ApiException(ErrorCode.INVALID_REQUEST);
    }
    throw new ApiException(ErrorCode.INVALID_REQUEST);
  }

  private static @Nullable String readText(
      JsonNode input, String field, ErrorCode error, boolean nullable) {
    var value = input.get(field);
    if (value == null || (nullable && value.isNull())) {
      return null;
    }
    if (!value.isString()) {
      throw new ApiException(error, field);
    }
    return value.asString();
  }

  private static long expectedVersion(@Nullable String header) {
    if (header == null || header.isBlank() || "*".equals(header.trim())) {
      throw new ApiException(ErrorCode.PRECONDITION_REQUIRED);
    }
    String value = header.trim();
    if (value.startsWith("W/")) {
      value = value.substring(2);
    }
    if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
      value = value.substring(1, value.length() - 1);
    }
    try {
      return Long.parseLong(value);
    } catch (NumberFormatException exception) {
      return -1;
    }
  }

  private static ResponseEntity<ProfileResponse> response(OwnProfile profile) {
    return ResponseEntity.ok()
        .eTag(etag(profile.version()))
        .cacheControl(CacheControl.noStore())
        .body(
            new ProfileResponse(
                profile.userId(),
                profile.nickname(),
                profile.email(),
                false,
                profile.avatarId(),
                profile.registeredAt(),
                new Stats(
                    profile.goalsCreated(),
                    profile.resultsPublished(),
                    profile.averageSelfScore())));
  }

  private static String etag(long version) {
    return "\"" + version + "\"";
  }

  @JsonNaming(SnakeCaseStrategy.class)
  record ProfileResponse(
      UUID userId,
      String nickname,
      String email,
      boolean emailVisibleToOthers,
      @Nullable String avatarId,
      Instant registeredAt,
      Stats stats) {}

  @JsonNaming(SnakeCaseStrategy.class)
  record Stats(int goalsCreated, int resultsPublished, BigDecimal averageSelfScore) {}
}
