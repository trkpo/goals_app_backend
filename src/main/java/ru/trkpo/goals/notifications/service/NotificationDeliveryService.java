package ru.trkpo.goals.notifications.service;

import java.time.Clock;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.trkpo.goals.notifications.domain.DueReminder;
import ru.trkpo.goals.notifications.mail.ReminderMail;
import ru.trkpo.goals.notifications.persistence.NotificationDeliveryStore;

@Service
public class NotificationDeliveryService {

  private final NotificationDeliveryStore store;
  private final ReminderMail mail;
  private final Clock clock;

  public NotificationDeliveryService(
      NotificationDeliveryStore store, ReminderMail mail, Clock clock) {
    this.store = store;
    this.mail = mail;
    this.clock = clock;
  }

  @Transactional
  public int processDue() {
    int processed = 0;
    for (DueReminder reminder : store.lockDue(50)) {
      Instant now = Instant.now(clock);
      if (store.notificationExists(reminder.goalId())) {
        store.disableReminder(reminder.goalId(), now);
        continue;
      }

      String emailStatus = "not_requested";
      if (reminder.emailDuplicateEnabled()) {
        emailStatus =
            mail.send(reminder.goalId(), reminder.email(), reminder.title()) ? "sent" : "failed";
      }

      store.insertNotification(
          reminder.goalId(), reminder.userId(), reminder.scheduledAt(), now, emailStatus);
      store.disableReminder(reminder.goalId(), now);
      processed++;
    }
    return processed;
  }
}
