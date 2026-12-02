package ru.trkpo.goals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import ru.trkpo.goals.notifications.service.NotificationDeliveryService;

@Import({TestcontainersConfiguration.class, NotificationDeliveryTests.MailConfig.class})
@SpringBootTest(
    properties = {"notifications.delivery.enabled=false", "MAIL_FROM=reminders@example.com"})
class NotificationDeliveryTests {

  @TestConfiguration
  static class MailConfig {

    @Bean
    @Primary
    JavaMailSender testMailSender() {
      return mock(JavaMailSender.class);
    }
  }

  @Autowired private NotificationDeliveryService delivery;
  @Autowired private JdbcClient db;
  @Autowired private JavaMailSender mailSender;

  private UUID userId;
  private UUID goalId;

  @BeforeEach
  void setUp() {
    db.sql("delete from notifications.notifications").update();
    db.sql("delete from notifications.reminders").update();
    db.sql("delete from notifications.settings").update();
    reset(mailSender);
    userId = insertUser(null);
    goalId = insertGoal(userId, "active");
  }

  @Test
  void deliversDueReminderWithoutEmailAndDisablesIt() {
    insertReminder(goalId, userId, OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(1));

    assertThat(delivery.processDue()).isEqualTo(1);

    assertThat(notificationCount(goalId)).isEqualTo(1);
    assertThat(emailStatus(goalId)).isEqualTo("not_requested");
    assertThat(deliveredAt(goalId)).isNotNull();
    assertThat(reminderEnabled(goalId)).isFalse();
    assertThat(reminderScheduledAt(goalId)).isNull();
    verifyNoInteractions(mailSender);

    assertThat(delivery.processDue()).isZero();
    assertThat(notificationCount(goalId)).isEqualTo(1);
  }

  @Test
  void sendsEmailWhenDuplicationIsEnabled() {
    enableEmailDuplication();
    insertReminder(goalId, userId, OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(1));

    delivery.processDue();

    assertThat(emailStatus(goalId)).isEqualTo("sent");
    verify(mailSender).send(any(SimpleMailMessage.class));
  }

  @Test
  void persistsNotificationBeforeSendingEmail() {
    enableEmailDuplication();
    insertReminder(goalId, userId, OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(1));
    doAnswer(
            invocation -> {
              assertThat(notificationCount(goalId)).isEqualTo(1);
              assertThat(reminderEnabled(goalId)).isFalse();
              return null;
            })
        .when(mailSender)
        .send(any(SimpleMailMessage.class));

    assertThat(delivery.processDue()).isEqualTo(1);

    assertThat(emailStatus(goalId)).isEqualTo("sent");
  }

  @Test
  void marksEmailAsFailedWhenSmtpFails() {
    enableEmailDuplication();
    doThrow(new MailSendException("smtp is down"))
        .when(mailSender)
        .send(any(SimpleMailMessage.class));
    insertReminder(goalId, userId, OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(1));

    delivery.processDue();

    assertThat(emailStatus(goalId)).isEqualTo("failed");
  }

  @Test
  void ignoresFutureReminder() {
    insertReminder(goalId, userId, OffsetDateTime.now(ZoneOffset.UTC).plusDays(1));

    assertThat(delivery.processDue()).isZero();
    assertThat(notificationCount(goalId)).isZero();
    assertThat(reminderEnabled(goalId)).isTrue();
  }

  @Test
  void ignoresCompletedGoalAndDeletedUser() {
    UUID completedGoal = insertGoal(userId, "completed");
    insertReminder(completedGoal, userId, OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(1));
    UUID deletedUserId = insertUser(OffsetDateTime.now(ZoneOffset.UTC));
    UUID deletedUserGoal = insertGoal(deletedUserId, "active");
    insertReminder(
        deletedUserGoal, deletedUserId, OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(1));

    assertThat(delivery.processDue()).isZero();
    assertThat(notificationCount(completedGoal)).isZero();
    assertThat(notificationCount(deletedUserGoal)).isZero();
  }

  @Test
  void existingNotificationIsNotDuplicated() {
    insertNotification(goalId, userId, "not_requested");
    insertReminder(goalId, userId, OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(1));

    assertThat(delivery.processDue()).isZero();
    assertThat(notificationCount(goalId)).isEqualTo(1);
    assertThat(reminderEnabled(goalId)).isFalse();
  }

  private void enableEmailDuplication() {
    db.sql(
            """
            insert into notifications.settings (user_id, email_duplicate_enabled)
            values (:userId, true)
            """)
        .param("userId", userId)
        .update();
  }

  private UUID insertUser(OffsetDateTime deletedAt) {
    UUID id = UUID.randomUUID();
    db.sql(
            """
            insert into identity.users
                (id, email, password_hash, email_confirmed_at, deleted_at)
            values (:id, :email, 'hash', now(), :deletedAt)
            """)
        .param("id", id)
        .param("email", id + "@example.com")
        .param("deletedAt", deletedAt)
        .update();
    return id;
  }

  private UUID insertGoal(UUID ownerId, String status) {
    UUID id = UUID.randomUUID();
    OffsetDateTime completedAt =
        "completed".equals(status) ? OffsetDateTime.now(ZoneOffset.UTC) : null;
    db.sql(
            """
            insert into goals.goals
                (id, user_id, title, goal_text, path_text, expected_result, status,
                 planned_end_at, completed_at, version)
            values
                (:id, :userId, 'Reminder goal', 'Goal text', 'Path text', 'Expected result',
                 cast(:status as goals.goal_status), now() + interval '30 days',
                 :completedAt, 1)
            """)
        .param("id", id)
        .param("userId", ownerId)
        .param("status", status)
        .param("completedAt", completedAt)
        .update();
    return id;
  }

  private void insertReminder(UUID targetGoalId, UUID ownerId, OffsetDateTime scheduledAt) {
    db.sql(
            """
            insert into notifications.reminders
                (goal_id, user_id, enabled, remind_after_days, scheduled_at)
            values (:goalId, :userId, true, 3, :scheduledAt)
            """)
        .param("goalId", targetGoalId)
        .param("userId", ownerId)
        .param("scheduledAt", scheduledAt)
        .update();
  }

  private void insertNotification(UUID targetGoalId, UUID ownerId, String emailStatus) {
    db.sql(
            """
            insert into notifications.notifications
                (goal_id, user_id, scheduled_at, delivered_at, email_status)
            values (:goalId, :userId, now(), now(),
                    cast(:emailStatus as notifications.email_delivery_status))
            """)
        .param("goalId", targetGoalId)
        .param("userId", ownerId)
        .param("emailStatus", emailStatus)
        .update();
  }

  private int notificationCount(UUID targetGoalId) {
    return db.sql("select count(*) from notifications.notifications where goal_id = :goalId")
        .param("goalId", targetGoalId)
        .query(Integer.class)
        .single();
  }

  private String emailStatus(UUID targetGoalId) {
    return db.sql(
            "select email_status::text from notifications.notifications where goal_id = :goalId")
        .param("goalId", targetGoalId)
        .query(String.class)
        .single();
  }

  private OffsetDateTime deliveredAt(UUID targetGoalId) {
    return db.sql("select delivered_at from notifications.notifications where goal_id = :goalId")
        .param("goalId", targetGoalId)
        .query(OffsetDateTime.class)
        .single();
  }

  private boolean reminderEnabled(UUID targetGoalId) {
    return db.sql("select enabled from notifications.reminders where goal_id = :goalId")
        .param("goalId", targetGoalId)
        .query(Boolean.class)
        .single();
  }

  private OffsetDateTime reminderScheduledAt(UUID targetGoalId) {
    return db.sql("select scheduled_at from notifications.reminders where goal_id = :goalId")
        .param("goalId", targetGoalId)
        .query(OffsetDateTime.class)
        .optional()
        .orElse(null);
  }
}
