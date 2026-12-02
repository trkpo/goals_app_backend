package ru.trkpo.goals;

import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import ru.trkpo.goals.identity.service.AccessTokens;
import tools.jackson.databind.json.JsonMapper;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class NotificationListTests {

  private static final String NOTIFICATIONS = "/api/v1/notifications";
  private static final OffsetDateTime BASE_TIME =
      OffsetDateTime.of(2026, 11, 1, 12, 0, 0, 0, ZoneOffset.UTC);

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient db;
  @Autowired private AccessTokens tokens;
  @Autowired private JsonMapper json;

  private UUID userId;
  private UUID otherId;
  private String token;

  @BeforeEach
  void setUp() {
    db.sql("delete from notifications.notifications").update();
    userId = insertUser();
    otherId = insertUser();
    token = tokens.issue(userId).value();
  }

  @Test
  void returnsOnlyCurrentUsersNotificationsWithFields() throws Exception {
    UUID notificationId = insertNotification(userId, BASE_TIME, null, "failed");
    insertNotification(otherId, BASE_TIME.plusHours(1), BASE_TIME.plusHours(2), "sent");

    mvc.perform(get(NOTIFICATIONS).header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(1))
        .andExpect(jsonPath("$.items[0].notification_id").value(notificationId.toString()))
        .andExpect(jsonPath("$.items[0].goal_id").isString())
        .andExpect(jsonPath("$.items[0].scheduled_at").value("2026-11-01T12:00:00Z"))
        .andExpect(jsonPath("$.items[0].delivered_at").value(nullValue()))
        .andExpect(jsonPath("$.items[0].email_status").value("failed"));
  }

  @Test
  void notificationsAreOrderedNewestFirstAndPaginated() throws Exception {
    insertNotification(userId, BASE_TIME, null, "not_requested");
    UUID second = insertNotification(userId, BASE_TIME.plusHours(1), null, "not_requested");
    UUID third = insertNotification(userId, BASE_TIME.plusHours(2), null, "not_requested");

    MvcResult first =
        mvc.perform(
                get(NOTIFICATIONS).header(HttpHeaders.AUTHORIZATION, auth()).param("limit", "1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].notification_id").value(third.toString()))
            .andReturn();
    String cursor =
        json.readTree(first.getResponse().getContentAsString()).get("next_cursor").asString();

    mvc.perform(
            get(NOTIFICATIONS)
                .header(HttpHeaders.AUTHORIZATION, auth())
                .param("limit", "1")
                .param("cursor", cursor))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].notification_id").value(second.toString()));
  }

  @Test
  void emptyListReturnsEmptyPage() throws Exception {
    mvc.perform(get(NOTIFICATIONS).header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items").isEmpty())
        .andExpect(jsonPath("$.next_cursor").value(nullValue()));
  }

  @Test
  void notificationsRequireAuthentication() throws Exception {
    mvc.perform(get(NOTIFICATIONS)).andExpect(status().isUnauthorized());
  }

  @Test
  void invalidParametersReturnContractErrors() throws Exception {
    mvc.perform(get(NOTIFICATIONS).header(HttpHeaders.AUTHORIZATION, auth()).param("limit", "0"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
        .andExpect(jsonPath("$.field").value("limit"));

    mvc.perform(
            get(NOTIFICATIONS)
                .header(HttpHeaders.AUTHORIZATION, auth())
                .param("cursor", "not-a-cursor"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
  }

  private String auth() {
    return "Bearer " + token;
  }

  private UUID insertUser() {
    UUID id = UUID.randomUUID();
    db.sql(
            """
            insert into identity.users (id, email, password_hash, email_confirmed_at)
            values (:id, :email, 'hash', now())
            """)
        .param("id", id)
        .param("email", id + "@example.com")
        .update();
    return id;
  }

  private UUID insertNotification(
      UUID ownerId, OffsetDateTime scheduledAt, OffsetDateTime deliveredAt, String emailStatus) {
    UUID goalId = UUID.randomUUID();
    db.sql(
            """
            insert into goals.goals
                (id, user_id, title, goal_text, path_text, expected_result, status,
                 planned_end_at, version)
            values
                (:id, :userId, 'Notification goal', 'Goal text', 'Path text', 'Expected result',
                 'active', now() + interval '30 days', 1)
            """)
        .param("id", goalId)
        .param("userId", ownerId)
        .update();
    return db.sql(
            """
            insert into notifications.notifications
                (goal_id, user_id, scheduled_at, delivered_at, email_status)
            values (:goalId, :userId, :scheduledAt, :deliveredAt,
                    cast(:emailStatus as notifications.email_delivery_status))
            returning id
            """)
        .param("goalId", goalId)
        .param("userId", ownerId)
        .param("scheduledAt", scheduledAt)
        .param("deliveredAt", deliveredAt)
        .param("emailStatus", emailStatus)
        .query(UUID.class)
        .single();
  }
}
