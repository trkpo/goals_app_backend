package ru.trkpo.goals.notifications.web;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.trkpo.goals.common.error.ApiException;
import ru.trkpo.goals.common.error.ErrorCode;
import ru.trkpo.goals.identity.web.AuthenticationWebConfiguration;
import ru.trkpo.goals.notifications.domain.NotificationItem;
import ru.trkpo.goals.notifications.domain.NotificationPage;
import ru.trkpo.goals.notifications.service.NotificationListService;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

@RestController
@RequestMapping("/api/v1/notifications")
class NotificationListController {

  private final NotificationListService notifications;

  NotificationListController(NotificationListService notifications) {
    this.notifications = notifications;
  }

  @GetMapping
  NotificationPageResponse list(
      @RequestAttribute(AuthenticationWebConfiguration.AUTHENTICATED_USER) UUID userId,
      @RequestParam(defaultValue = "20") int limit,
      @RequestParam(required = false) @Nullable String cursor) {
    if (limit < 1 || limit > 100) {
      throw new ApiException(ErrorCode.INVALID_REQUEST, "limit");
    }
    return NotificationPageResponse.from(notifications.list(userId, limit, cursor));
  }

  @JsonNaming(SnakeCaseStrategy.class)
  record NotificationPageResponse(
      List<NotificationItemResponse> items, @Nullable String nextCursor) {

    static NotificationPageResponse from(NotificationPage page) {
      return new NotificationPageResponse(
          page.items().stream().map(NotificationItemResponse::from).toList(), page.nextCursor());
    }
  }

  @JsonNaming(SnakeCaseStrategy.class)
  record NotificationItemResponse(
      UUID notificationId,
      UUID goalId,
      Instant scheduledAt,
      @Nullable Instant deliveredAt,
      String emailStatus) {

    static NotificationItemResponse from(NotificationItem item) {
      return new NotificationItemResponse(
          item.notificationId(),
          item.goalId(),
          item.scheduledAt(),
          item.deliveredAt(),
          item.emailStatus());
    }
  }
}
