package ru.trkpo.goals.notifications.service;

import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.trkpo.goals.notifications.domain.NotificationItem;
import ru.trkpo.goals.notifications.domain.NotificationPage;
import ru.trkpo.goals.notifications.persistence.NotificationListStore;

@Service
public class NotificationListService {

  private final NotificationListStore store;

  public NotificationListService(NotificationListStore store) {
    this.store = store;
  }

  @Transactional(readOnly = true)
  public NotificationPage list(UUID userId, int limit, @Nullable String cursor) {
    var decoded = NotificationCursorCodec.decode(cursor);
    var rows = store.findPage(userId, decoded, limit + 1);
    boolean hasMore = rows.size() > limit;
    var page = hasMore ? rows.subList(0, limit) : rows;
    String nextCursor = null;

    if (hasMore && !page.isEmpty()) {
      NotificationItem last = page.get(page.size() - 1);
      nextCursor = NotificationCursorCodec.encode(last.scheduledAt(), last.notificationId());
    }

    return new NotificationPage(List.copyOf(page), nextCursor);
  }
}
