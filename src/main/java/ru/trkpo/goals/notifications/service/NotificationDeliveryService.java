package ru.trkpo.goals.notifications.service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.trkpo.goals.notifications.domain.DueReminder;
import ru.trkpo.goals.notifications.mail.ReminderMail;
import ru.trkpo.goals.notifications.persistence.NotificationDeliveryStore;

@Service
public class NotificationDeliveryService {

  private final NotificationDeliveryStore store;
  private final ReminderMail mail;
  private final Clock clock;
  private final TransactionTemplate transactions;

  public NotificationDeliveryService(
      NotificationDeliveryStore store,
      ReminderMail mail,
      Clock clock,
      PlatformTransactionManager transactionManager) {
    this.store = store;
    this.mail = mail;
    this.clock = clock;
    this.transactions = new TransactionTemplate(transactionManager);
  }

  /**
   * Сначала фиксирует доставку и отключает напоминание, затем отправляет письмо. Так повторный
   * запуск не отправит письмо ещё раз, даже если отправка или следующий коммит упадут.
   */
  public int processDue() {
    List<DueReminder> claimed = transactions.execute(status -> claimDue());
    if (claimed == null || claimed.isEmpty()) {
      return 0;
    }

    for (DueReminder reminder : claimed) {
      if (!reminder.emailDuplicateEnabled()) {
        continue;
      }

      boolean sent = mail.send(reminder.goalId(), reminder.email(), reminder.title());
      String emailStatus = sent ? "sent" : "failed";
      transactions.executeWithoutResult(
          status -> store.updateEmailStatus(reminder.goalId(), emailStatus, Instant.now(clock)));
    }
    return claimed.size();
  }

  private List<DueReminder> claimDue() {
    var claimed = new ArrayList<DueReminder>();
    for (DueReminder reminder : store.lockDue(50)) {
      Instant now = Instant.now(clock);
      if (store.notificationExists(reminder.goalId())) {
        store.disableReminder(reminder.goalId(), now);
        continue;
      }

      store.insertNotification(
          reminder.goalId(), reminder.userId(), reminder.scheduledAt(), now, "not_requested");
      store.disableReminder(reminder.goalId(), now);
      claimed.add(reminder);
    }
    return claimed;
  }
}
