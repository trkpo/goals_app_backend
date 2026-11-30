package ru.trkpo.goals.identity.service;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Locale;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.trkpo.goals.common.error.ApiException;
import ru.trkpo.goals.common.error.ErrorCode;
import ru.trkpo.goals.identity.domain.Identity;
import ru.trkpo.goals.identity.mail.VerificationMail;
import ru.trkpo.goals.identity.persistence.IdentityStore;
import ru.trkpo.goals.identity.service.AuthRateLimits.CodePurpose;

@Service
public class Registration {

  private static final Duration CODE_TTL = Duration.ofMinutes(10);

  private final IdentityStore store;
  private final PasswordEncoder passwords;
  private final AuthRateLimits rateLimits;
  private final VerificationMail mail;
  private final SecureRandom random = new SecureRandom();

  public Registration(
      IdentityStore store,
      PasswordEncoder passwords,
      AuthRateLimits rateLimits,
      VerificationMail mail) {
    this.store = store;
    this.passwords = passwords;
    this.rateLimits = rateLimits;
    this.mail = mail;
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public Result register(String email, String password) {
    var identity =
        store
            .createPendingUser(email, passwords.encode(password))
            .orElseThrow(() -> new ApiException(ErrorCode.EMAIL_TAKEN, "email"));
    rateLimits.recordCodeRequest(CodePurpose.EMAIL_CONFIRMATION, email);
    String code = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
    store.saveConfirmationCode(identity.id(), passwords.encode(code), CODE_TTL);
    return new Result(identity, mail.sendConfirmation(email, code), CODE_TTL.toSeconds());
  }

  public record Result(Identity identity, boolean confirmationSent, long expiresIn) {}
}
