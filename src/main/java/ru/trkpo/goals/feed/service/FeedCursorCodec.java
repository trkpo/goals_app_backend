package ru.trkpo.goals.feed.service;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import ru.trkpo.goals.common.error.ApiException;
import ru.trkpo.goals.common.error.ErrorCode;
import ru.trkpo.goals.feed.domain.FeedCursor;

final class FeedCursorCodec {

  private static final int PARTS = 4;

  private FeedCursorCodec() {}

  static String encode(String sort, long popularity, Instant publishedAt, UUID id) {
    String value = sort + "|" + popularity + "|" + publishedAt + "|" + id;
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(value.getBytes(StandardCharsets.UTF_8));
  }

  @Nullable
  static FeedCursor decode(@Nullable String cursor, String expectedSort) {
    if (cursor == null || cursor.isBlank()) {
      return null;
    }
    try {
      String value = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
      String[] parts = value.split("\\|", PARTS);
      if (parts.length != PARTS) {
        throw new IllegalArgumentException("Invalid feed cursor");
      }
      FeedCursor decoded =
          new FeedCursor(
              parts[0],
              Long.parseLong(parts[1]),
              Instant.parse(parts[2]),
              UUID.fromString(parts[3]));
      if (!decoded.sort().equals(expectedSort)) {
        throw new IllegalArgumentException("Cursor belongs to another sort");
      }
      return decoded;
    } catch (RuntimeException exception) {
      throw new ApiException(ErrorCode.INVALID_CURSOR);
    }
  }
}
