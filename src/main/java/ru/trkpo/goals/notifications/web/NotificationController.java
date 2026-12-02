package ru.trkpo.goals.notifications.web;

import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.trkpo.goals.common.error.ApiException;
import ru.trkpo.goals.common.error.ErrorCode;
import ru.trkpo.goals.common.idempotency.Idempotency;
import ru.trkpo.goals.identity.web.AuthenticationWebConfiguration;
import ru.trkpo.goals.notifications.domain.GoalReminder;
import ru.trkpo.goals.notifications.domain.NotificationSettings;
import ru.trkpo.goals.notifications.service.NotificationService;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;
import tools.jackson.databind.json.JsonMapper;

@RestController
@RequestMapping("/api/v1/notifications")
class NotificationController {

  private final NotificationService notifications;
  private final Idempotency idempotency;
  private final JsonMapper json;

  NotificationController(
      NotificationService notifications, Idempotency idempotency, JsonMapper json) {
    this.notifications = notifications;
    this.idempotency = idempotency;
    this.json = json;
  }

  @GetMapping("/settings")
  SettingsResponse settings(
      @RequestAttribute(AuthenticationWebConfiguration.AUTHENTICATED_USER) UUID userId) {
    return SettingsResponse.from(notifications.settings(userId));
  }

  @PatchMapping(path = "/settings", consumes = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<byte[]> updateSettings(
      @RequestAttribute(AuthenticationWebConfiguration.AUTHENTICATED_USER) UUID userId,
      @RequestBody(required = false) byte[] body,
      HttpServletRequest request) {
    return idempotency.executeHttp(
        userId,
        request,
        "/api/v1/notifications/settings",
        body,
        () -> {
          var input = readSettings(body);
          return ResponseEntity.ok()
              .body(
                  SettingsResponse.from(
                      notifications.updateSettings(
                          userId, input.emailDuplicateEnabled(), input.defaultRemindAfterDays())));
        });
  }

  @PutMapping(path = "/activity", consumes = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<byte[]> setActivity(
      @RequestAttribute(AuthenticationWebConfiguration.AUTHENTICATED_USER) UUID userId,
      @RequestBody(required = false) byte[] body,
      HttpServletRequest request) {
    return idempotency.executeHttp(
        userId,
        request,
        "/api/v1/notifications/activity",
        body,
        () -> {
          var input = readActivity(body);
          return ResponseEntity.ok()
              .body(
                  ActivityResponse.from(
                      notifications.setActivity(
                          userId, input.goalId(), input.enabled(), input.remindAfterDays())));
        });
  }

  private SettingsInput readSettings(byte[] body) {
    if (body == null || body.length == 0) {
      throw new ApiException(ErrorCode.REQUIRED_FIELD);
    }
    try {
      var tree = json.readTree(body);
      if (tree == null || !tree.isObject()) {
        throw new ApiException(ErrorCode.INVALID_REQUEST);
      }
      Boolean emailDuplicateEnabled = null;
      Integer defaultRemindAfterDays = null;

      if (tree.has("email_duplicate_enabled")) {
        var value = tree.get("email_duplicate_enabled");
        if (!value.isBoolean()) {
          throw new ApiException(ErrorCode.INVALID_REQUEST, "email_duplicate_enabled");
        }
        emailDuplicateEnabled = value.asBoolean();
      }
      if (tree.has("default_remind_after_days")) {
        var value = tree.get("default_remind_after_days");
        if (!value.isIntegralNumber()) {
          throw new ApiException(ErrorCode.INVALID_REQUEST, "default_remind_after_days");
        }
        defaultRemindAfterDays = value.asInt();
        validateDays(defaultRemindAfterDays, "default_remind_after_days");
      }
      if (emailDuplicateEnabled == null && defaultRemindAfterDays == null) {
        throw new ApiException(ErrorCode.REQUIRED_FIELD);
      }
      return new SettingsInput(emailDuplicateEnabled, defaultRemindAfterDays);
    } catch (ApiException exception) {
      throw exception;
    } catch (RuntimeException exception) {
      throw new ApiException(ErrorCode.INVALID_REQUEST);
    }
  }

  private ActivityInput readActivity(byte[] body) {
    if (body == null || body.length == 0) {
      throw new ApiException(ErrorCode.GOAL_ID_REQUIRED);
    }
    try {
      var tree = json.readTree(body);
      if (tree == null || !tree.isObject()) {
        throw new ApiException(ErrorCode.INVALID_REQUEST);
      }
      var goalIdNode = tree.get("goal_id");
      if (goalIdNode == null || goalIdNode.isNull()) {
        throw new ApiException(ErrorCode.GOAL_ID_REQUIRED);
      }
      if (!goalIdNode.isString()) {
        throw new ApiException(ErrorCode.INVALID_REQUEST, "goal_id");
      }
      UUID goalId;
      try {
        goalId = UUID.fromString(goalIdNode.asString());
      } catch (IllegalArgumentException exception) {
        throw new ApiException(ErrorCode.INVALID_REQUEST, "goal_id");
      }
      var enabledNode = tree.get("enabled");
      if (enabledNode == null || enabledNode.isNull()) {
        throw new ApiException(ErrorCode.REQUIRED_FIELD, "enabled");
      }
      if (!enabledNode.isBoolean()) {
        throw new ApiException(ErrorCode.INVALID_REQUEST, "enabled");
      }
      Integer remindAfterDays = null;
      if (tree.has("remind_after_days")) {
        var value = tree.get("remind_after_days");
        if (!value.isIntegralNumber()) {
          throw new ApiException(ErrorCode.INVALID_REQUEST, "remind_after_days");
        }
        remindAfterDays = value.asInt();
        validateDays(remindAfterDays, "remind_after_days");
      }
      return new ActivityInput(goalId, enabledNode.asBoolean(), remindAfterDays);
    } catch (ApiException exception) {
      throw exception;
    } catch (RuntimeException exception) {
      throw new ApiException(ErrorCode.INVALID_REQUEST);
    }
  }

  private static void validateDays(int days, String field) {
    if (days < 1 || days > 365) {
      throw new ApiException(ErrorCode.INVALID_REMIND_AFTER_DAYS, field);
    }
  }

  private record SettingsInput(
      @Nullable Boolean emailDuplicateEnabled, @Nullable Integer defaultRemindAfterDays) {}

  private record ActivityInput(UUID goalId, boolean enabled, @Nullable Integer remindAfterDays) {}

  @JsonNaming(SnakeCaseStrategy.class)
  record SettingsResponse(boolean emailDuplicateEnabled, int defaultRemindAfterDays) {

    static SettingsResponse from(NotificationSettings settings) {
      return new SettingsResponse(
          settings.emailDuplicateEnabled(), settings.defaultRemindAfterDays());
    }
  }

  @JsonNaming(SnakeCaseStrategy.class)
  record ActivityResponse(UUID goalId, boolean enabled, @Nullable Integer remindAfterDays) {

    static ActivityResponse from(GoalReminder reminder) {
      return new ActivityResponse(
          reminder.goalId(), reminder.enabled(), reminder.remindAfterDays());
    }
  }
}
