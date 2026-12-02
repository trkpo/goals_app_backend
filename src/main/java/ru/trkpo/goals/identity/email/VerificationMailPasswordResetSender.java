package ru.trkpo.goals.identity.email;

import org.springframework.stereotype.Component;
import ru.trkpo.goals.identity.mail.VerificationMail;

/** Отправляет код восстановления через общий почтовый сервис. */
@Component
public class VerificationMailPasswordResetSender implements PasswordResetEmailSender {

  private final VerificationMail mail;

  public VerificationMailPasswordResetSender(VerificationMail mail) {
    this.mail = mail;
  }

  @Override
  public void send(PasswordResetEmail message) {
    mail.sendPasswordReset(message.email(), message.code());
  }
}
