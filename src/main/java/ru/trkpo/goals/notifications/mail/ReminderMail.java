package ru.trkpo.goals.notifications.mail;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

@Service
public class ReminderMail {

  private static final Logger log = LoggerFactory.getLogger(ReminderMail.class);

  private final ObjectProvider<JavaMailSender> senders;
  private final String from;

  public ReminderMail(ObjectProvider<JavaMailSender> senders, @Value("${MAIL_FROM:}") String from) {
    this.senders = senders;
    this.from = from;
  }

  public boolean send(UUID goalId, String recipient, String goalTitle) {
    JavaMailSender sender = senders.getIfAvailable();
    if (sender == null || from.isBlank()) {
      log.debug("SMTP is not configured, reminder e-mail is skipped");
      return false;
    }

    var message = new SimpleMailMessage();
    message.setFrom(from);
    message.setTo(recipient);
    message.setSubject("Напоминание о цели «" + goalTitle + "»");
    message.setText(
        "Пора вернуться к цели «"
            + goalTitle
            + "».\n\nОткрыть цель можно в приложении Goals App.\n"
            + "Ссылка: /goals/"
            + goalId
            + "\n");

    try {
      sender.send(message);
      return true;
    } catch (MailException exception) {
      log.warn("SMTP failed to deliver reminder for goal {}", goalId);
      return false;
    }
  }
}
