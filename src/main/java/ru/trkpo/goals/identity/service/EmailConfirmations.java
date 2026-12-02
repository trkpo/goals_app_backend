package ru.trkpo.goals.identity.service;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.trkpo.goals.common.error.ApiException;
import ru.trkpo.goals.common.error.ErrorCode;
import ru.trkpo.goals.identity.mail.VerificationMail;
import ru.trkpo.goals.identity.persistence.IdentityStore;
import ru.trkpo.goals.identity.service.AuthRateLimits.CodePurpose;

@Service
public class EmailConfirmations {

  public static final Duration CODE_TTL = Duration.ofMinutes(10);
  private static final Pattern CODE_FORMAT = Pattern.compile("[0-9]{6}");

  private final IdentityStore store;
  private final PasswordEncoder passwords;
  private final AuthRateLimits rateLimits;
  private final VerificationMail mail;
  private final SecureRandom random = new SecureRandom();

  public EmailConfirmations(
      IdentityStore store,
      PasswordEncoder passwords,
      AuthRateLimits rateLimits,
      VerificationMail mail) {
    this.store = store;
    this.passwords = passwords;
    this.rateLimits = rateLimits;
    this.mail = mail;
  }

  @Transactional
  public void confirm(String email, String code) {
    // Every supplied code counts toward the limit, including malformed and unknown-address
    // attempts.
    rateLimits.recordCodeVerification(CodePurpose.EMAIL_CONFIRMATION, email);
    if (code == null || !CODE_FORMAT.matcher(code).matches()) {
      throw invalidCode();
    }

    var target =
        store.findEmailConfirmationTarget(email).orElseThrow(EmailConfirmations::invalidCode);
    var active =
        store.lockActiveConfirmationCode(target.id()).orElseThrow(EmailConfirmations::invalidCode);
    if (!passwords.matches(code, active.codeHash())) {
      throw invalidCode();
    }

    store.consumeConfirmationCode(active.id());
    store.markEmailConfirmed(target.id());
  }

  @Transactional
  public void resend(String email) {
    rateLimits.recordCodeRequest(CodePurpose.EMAIL_CONFIRMATION, email);

    // The public response stays uniform for unknown and already confirmed addresses.
    var target = store.findEmailConfirmationTarget(email).orElse(null);
    if (target == null || target.emailConfirmed()) {
      return;
    }

    String code = newCode();
    store.invalidateActiveConfirmationCodes(target.id());
    store.saveConfirmationCode(target.id(), passwords.encode(code), CODE_TTL);
    mail.sendConfirmation(target.email(), code);
  }

  private String newCode() {
    return String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
  }

  private static ApiException invalidCode() {
    return new ApiException(ErrorCode.INVALID_CODE, "code");
  }
}
