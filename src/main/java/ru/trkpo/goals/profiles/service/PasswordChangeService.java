package ru.trkpo.goals.profiles.service;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.trkpo.goals.common.error.ApiException;
import ru.trkpo.goals.common.error.ErrorCode;
import ru.trkpo.goals.identity.persistence.IdentityStore;
import ru.trkpo.goals.identity.security.PasswordPolicy;
import ru.trkpo.goals.identity.service.Sessions;

/** F_Prof_5: смена пароля с проверкой текущего и отзывом прочих сеансов. */
@Service
public class PasswordChangeService {

  private final IdentityStore identityStore;
  private final PasswordEncoder passwordEncoder;
  private final Sessions sessions;

  public PasswordChangeService(
      IdentityStore identityStore, PasswordEncoder passwordEncoder, Sessions sessions) {
    this.identityStore = identityStore;
    this.passwordEncoder = passwordEncoder;
    this.sessions = sessions;
  }

  @Transactional
  public void changePassword(
      UUID userId,
      @Nullable UUID currentSessionId,
      @Nullable String currentPassword,
      @Nullable String newPassword) {
    if (currentSessionId == null) {
      throw new ApiException(ErrorCode.UNAUTHORIZED);
    }

    var credentials =
        identityStore
            .lockCredentials(userId)
            .orElseThrow(() -> new ApiException(ErrorCode.UNAUTHORIZED));

    // BCrypt сравнивает не больше 72 байт; длинный ввод отклоняем, а не обрезаем.
    if (currentPassword == null
        || currentPassword.getBytes(StandardCharsets.UTF_8).length > 72
        || !passwordEncoder.matches(currentPassword, credentials.passwordHash())) {
      throw new ApiException(ErrorCode.INVALID_PASSWORD, "current_password");
    }

    if (!PasswordPolicy.isValid(newPassword)) {
      throw new ApiException(ErrorCode.WEAK_PASSWORD, "new_password", PasswordPolicy.MESSAGE);
    }

    identityStore.updatePassword(userId, passwordEncoder.encode(newPassword));

    // NF_Sec_4: текущий сеанс продолжает работать, все остальные отзываются.
    sessions.revokeOtherSessions(userId, currentSessionId);
  }
}
