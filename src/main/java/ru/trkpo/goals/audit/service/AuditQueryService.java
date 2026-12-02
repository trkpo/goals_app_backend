package ru.trkpo.goals.audit.service;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.trkpo.goals.audit.domain.AuditEventPage;
import ru.trkpo.goals.audit.persistence.AuditStore;

@Service
public class AuditQueryService {

  private final AuditStore store;

  public AuditQueryService(AuditStore store) {
    this.store = store;
  }

  @Transactional(readOnly = true)
  public AuditEventPage list(
      @Nullable UUID userId,
      @Nullable String entityType,
      @Nullable Instant from,
      @Nullable Instant to,
      int limit,
      @Nullable String cursor) {
    var decoded = AuditCursorCodec.decode(cursor);
    var rows = store.findPage(userId, entityType, from, to, decoded, limit + 1);
    boolean hasMore = rows.size() > limit;
    var items = hasMore ? rows.subList(0, limit) : rows;
    String nextCursor = null;
    if (hasMore && !items.isEmpty()) {
      var last = items.get(items.size() - 1);
      nextCursor = AuditCursorCodec.encode(last.occurredAt(), last.eventId());
    }
    return new AuditEventPage(items, nextCursor);
  }
}
