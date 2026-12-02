package ru.trkpo.goals.audit.service;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import ru.trkpo.goals.audit.domain.AuditCursor;
import ru.trkpo.goals.common.error.ApiException;
import ru.trkpo.goals.common.error.ErrorCode;

/** Непрозрачный курсор журнала: base64url от {@code occurredAt|id}. Клиент его не разбирает. */
final class AuditCursorCodec {

  private AuditCursorCodec() {}

  static String encode(Instant occurredAt, UUID id) {
    String value = occurredAt + "|" + id;
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(value.getBytes(StandardCharsets.UTF_8));
  }

  static AuditCursor decode(String cursor) {
    if (cursor == null || cursor.isBlank()) {
      return null;
    }
    try {
      String value = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
      int separator = value.lastIndexOf('|');
      if (separator < 0) {
        throw new IllegalArgumentException("Missing cursor separator");
      }
      return new AuditCursor(
          Instant.parse(value.substring(0, separator)),
          UUID.fromString(value.substring(separator + 1)));
    } catch (RuntimeException exception) {
      throw new ApiException(ErrorCode.INVALID_CURSOR);
    }
  }
}
