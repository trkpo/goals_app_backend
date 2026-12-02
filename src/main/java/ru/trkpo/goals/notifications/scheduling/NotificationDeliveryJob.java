package ru.trkpo.goals.notifications.scheduling;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ru.trkpo.goals.notifications.service.NotificationDeliveryService;

@Component
public class NotificationDeliveryJob {

  private final NotificationDeliveryService delivery;

  public NotificationDeliveryJob(NotificationDeliveryService delivery) {
    this.delivery = delivery;
  }

  @Scheduled(fixedDelayString = "${NOTIFICATION_DELIVERY_DELAY_MS:60000}")
  void run() {
    delivery.processDue();
  }
}
