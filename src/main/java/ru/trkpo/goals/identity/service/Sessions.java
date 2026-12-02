package ru.trkpo.goals.identity.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.trkpo.goals.audit.service.AuditLog;
import ru.trkpo.goals.common.error.ApiException;
import ru.trkpo.goals.common.error.ErrorCode;
import ru.trkpo.goals.identity.domain.Identity;
import ru.trkpo.goals.identity.persistence.IdentityStore;

@Service
public class Sessions {

  public static final Duration REFRESH_TTL = Duration.ofDays(30);
  private static final Pattern REFRESH_FORMAT = Pattern.compile("[A-Za-z0-9_-]{43}");

  private final IdentityStore store;
  private final PasswordEncoder passwords;
  private final AccessTokens accessTokens;
  private final AuthRateLimits rateLimits;
  private final AuditLog audit;
  private final SecureRandom random = new SecureRandom();

  public Sessions(
      IdentityStore store,
      PasswordEncoder passwords,
      AccessTokens accessTokens,
      AuthRateLimits rateLimits,
      AuditLog audit) {
    this.store = store;
    this.passwords = passwords;
    this.accessTokens = accessTokens;
    this.rateLimits = rateLimits;
    this.audit = audit;
  }

  public record Grant(AccessTokens.Token access, String refresh) {}

  public record Login(Identity identity, Grant grant) {}

  @Transactional(noRollbackFor = ApiException.class)
  public Login login(String email, String password) {
    rateLimits.checkLogin(email);
    var credentials = authenticate(email, password);
    UUID userId = credentials.identity().id();
    String refresh = newRefreshToken();
    UUID sessionId = store.createSession(userId, hash(refresh), REFRESH_TTL);
    audit.record(
        userId, AuditLog.EntityType.SESSION, sessionId, AuditLog.Operation.CREATE, Map.of());
    return new Login(
        credentials.identity(), new Grant(accessTokens.issue(userId, sessionId), refresh));
  }

  private IdentityStore.Credentials authenticate(String email, String password) {
    var credentials =
        store
            .findCredentials(email)
            .filter(found -> found.identity().emailConfirmed())
            .orElseThrow(
                () -> {
                  rateLimits.recordFailedLogin(email);
                  return new ApiException(ErrorCode.USER_NOT_FOUND, "email");
                });

    // BCrypt uses at most 72 UTF-8 bytes. Avoid truncation and reject oversized input.
    if (password.getBytes(StandardCharsets.UTF_8).length > 72
        || !passwords.matches(password, credentials.passwordHash())) {
      rateLimits.recordFailedLogin(email);
      throw new ApiException(ErrorCode.INVALID_PASSWORD, "password");
    }

    return credentials;
  }

  @Transactional
  public Grant refresh(String refresh) {
    if (refresh == null || !REFRESH_FORMAT.matcher(refresh).matches()) {
      throw new ApiException(ErrorCode.REFRESH_INVALID);
    }

    // The row lock and both writes share one transaction. A second request sees the revocation.
    var previous =
        store
            .lockActiveSession(hash(refresh))
            .orElseThrow(() -> new ApiException(ErrorCode.REFRESH_INVALID));
    String replacement = newRefreshToken();
    UUID replacementId = store.createSession(previous.userId(), hash(replacement), REFRESH_TTL);
    store.markReplaced(previous.id(), replacementId);
    audit.record(
        previous.userId(),
        AuditLog.EntityType.SESSION,
        replacementId,
        AuditLog.Operation.CREATE,
        Map.of());
    audit.record(
        previous.userId(),
        AuditLog.EntityType.SESSION,
        previous.id(),
        AuditLog.Operation.UPDATE,
        Map.of("replaced_by_id", replacementId.toString()));
    return new Grant(accessTokens.issue(previous.userId(), replacementId), replacement);
  }

  @Transactional(readOnly = true)
  public Identity currentIdentity(UUID id) {
    return store
        .findConfirmedIdentity(id)
        .orElseThrow(() -> new ApiException(ErrorCode.UNAUTHORIZED));
  }

  /**
   * Проверяет, что access-токен привязан к действующему сеансу. Токены без {@code sid}
   * поддерживаются для совместимости: они проверяются только по подписи и сроку действия.
   */
  @Transactional(readOnly = true)
  public void requireActive(UUID userId, @Nullable UUID sessionId) {
    requireActiveSession(userId, sessionId);
  }

  /** Отзывает все сеансы пользователя, кроме текущего. */
  @Transactional
  public int revokeOtherSessions(UUID userId, UUID sessionId) {
    return store.revokeOtherSessions(userId, sessionId);
  }

  private void requireActiveSession(UUID userId, @Nullable UUID sessionId) {
    if (sessionId != null && !store.isActiveSession(userId, sessionId)) {
      throw new ApiException(ErrorCode.UNAUTHORIZED);
    }
  }

  private String newRefreshToken() {
    byte[] bytes = new byte[32];
    random.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  private static String hash(String refresh) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256")
                  .digest(refresh.getBytes(StandardCharsets.US_ASCII)));
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }
}
