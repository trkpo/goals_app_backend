package ru.trkpo.goals.profiles.service;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.trkpo.goals.common.error.ApiException;
import ru.trkpo.goals.common.error.ErrorCode;
import ru.trkpo.goals.identity.mail.VerificationMail;
import ru.trkpo.goals.identity.service.AuthRateLimits;
import ru.trkpo.goals.identity.service.AuthRateLimits.CodePurpose;
import ru.trkpo.goals.profiles.domain.OwnProfile;
import ru.trkpo.goals.profiles.persistence.ProfileStore;

@Service
public class OwnProfiles {

  private static final Pattern CODE_FORMAT = Pattern.compile("[0-9]{6}");

  private final ProfileStore store;
  private final AuthRateLimits limits;
  private final PasswordEncoder passwords;
  private final VerificationMail mail;
  private final SecureRandom random = new SecureRandom();

  public OwnProfiles(
      ProfileStore store, AuthRateLimits limits, PasswordEncoder passwords, VerificationMail mail) {
    this.store = store;
    this.limits = limits;
    this.passwords = passwords;
    this.mail = mail;
  }

  @Transactional(readOnly = true)
  public OwnProfile get(UUID userId) {
    return store.findOwnProfile(userId).orElseThrow(() -> new ApiException(ErrorCode.UNAUTHORIZED));
  }

  @Transactional
  public UpdateOutcome update(
      UUID userId,
      long expectedVersion,
      @Nullable String nickname,
      @Nullable String avatarId,
      boolean avatarSupplied,
      @Nullable String email) {
    var current = lockProfile(userId);
    if (expectedVersion != current.version()) {
      return new UpdateOutcome(current, true);
    }
    if (nickname != null) {
      int length = nickname.codePointCount(0, nickname.length());
      if (nickname.isBlank() || nickname.indexOf(0) >= 0 || length < 2 || length > 30) {
        throw new ApiException(ErrorCode.NICKNAME_INVALID, "nickname");
      }
    }
    if (avatarId != null && !store.avatarExists(avatarId)) {
      throw new ApiException(ErrorCode.AVATAR_INVALID, "avatar_id");
    }
    String nextNickname = nickname == null ? current.nickname() : nickname;
    String nextAvatar = avatarSupplied ? avatarId : current.avatarId();
    if (!current.nickname().equals(nextNickname)
        || !Objects.equals(current.avatarId(), nextAvatar)) {
      store.updateOwnProfile(userId, nextNickname, nextAvatar);
    }
    if (email != null) {
      String target = normalizeEmail(email);
      if (!target.equalsIgnoreCase(current.email())) {
        requestEmailChange(userId, target);
      }
    }
    return new UpdateOutcome(get(userId), false);
  }

  @Transactional
  public OwnProfile confirmEmail(UUID userId, @Nullable String code) {
    var current = lockProfile(userId);
    var pending = store.activeEmailChange(userId).orElseThrow(OwnProfiles::invalidCode);
    limits.recordCodeVerification(CodePurpose.PROFILE_EMAIL_CHANGE, pending.email());
    if (code == null
        || !CODE_FORMAT.matcher(code).matches()
        || !passwords.matches(code, pending.codeHash())) {
      throw invalidCode();
    }
    try {
      store.applyEmailChange(userId, pending.email());
    } catch (DuplicateKeyException exception) {
      throw new ApiException(ErrorCode.EMAIL_TAKEN, "email");
    }
    store.updateOwnProfile(userId, current.nickname(), current.avatarId());
    return get(userId);
  }

  private OwnProfile lockProfile(UUID userId) {
    if (!store.lockAccount(userId)) {
      throw new ApiException(ErrorCode.UNAUTHORIZED);
    }
    return get(userId);
  }

  private void requestEmailChange(UUID userId, String email) {
    if (store.emailInUse(email)) {
      throw new ApiException(ErrorCode.EMAIL_TAKEN, "email");
    }
    limits.recordCodeRequest(CodePurpose.PROFILE_EMAIL_CHANGE, email);
    String code = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
    store.saveEmailChange(userId, email, passwords.encode(code));
    if (!mail.sendConfirmation(email, code)) {
      throw new ApiException(ErrorCode.SERVICE_UNAVAILABLE);
    }
  }

  private static String normalizeEmail(String email) {
    String normalized = email.toLowerCase(Locale.ROOT);
    try {
      if (email.length() <= 254
          && normalized.length() <= 254
          && email.indexOf('\r') < 0
          && email.indexOf('\n') < 0
          && email.indexOf(0) < 0) {
        var address = new InternetAddress(email, true);
        address.validate();
        if (email.equals(address.getAddress()) && !address.isGroup()) {
          return normalized;
        }
      }
    } catch (AddressException exception) {
      throw new ApiException(ErrorCode.INVALID_EMAIL, "email");
    }
    throw new ApiException(ErrorCode.INVALID_EMAIL, "email");
  }

  private static ApiException invalidCode() {
    return new ApiException(ErrorCode.INVALID_CODE, "code");
  }

  public record UpdateOutcome(OwnProfile profile, boolean conflict) {}
}
