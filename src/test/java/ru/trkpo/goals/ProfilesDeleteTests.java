package ru.trkpo.goals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import ru.trkpo.goals.identity.service.AccessTokens;
import tools.jackson.databind.json.JsonMapper;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class ProfilesDeleteTests {

  private static final String ME = "/api/v1/profiles/me";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient db;
  @Autowired private JsonMapper json;
  @Autowired private AccessTokens tokens;

  private UUID userId;
  private UUID otherUserId;
  private UUID goalId;
  private UUID otherGoalId;
  private UUID publicationId;
  private UUID otherPublicationId;
  private String token;

  @BeforeEach
  void setUp() {
    userId = UUID.randomUUID();
    otherUserId = UUID.randomUUID();
    goalId = UUID.randomUUID();
    otherGoalId = UUID.randomUUID();

    insertUser(userId);
    insertUser(otherUserId);
    insertProfile(userId, "delete-me");
    insertProfile(otherUserId, "keep-me");
    insertGoal(goalId, userId);
    insertGoal(otherGoalId, otherUserId);
    publicationId = insertPublication(goalId, userId);
    otherPublicationId = insertPublication(otherGoalId, otherUserId);
    insertReaction(publicationId, otherUserId);
    insertReaction(otherPublicationId, userId);
    insertReminder(goalId, userId);
    insertNotification(goalId, userId);
    insertSession(userId);
    insertEmailConfirmationCode(userId);
    insertPasswordResetRequest(userId);
    insertNotificationSettings(userId);
    insertAuthRateAttempt(userId);
    db.sql(
            """
            insert into identity.password_recovery_events (email, action, created_at)
            values (:email, 'request', now())
            """)
        .param("email", userEmail())
        .update();
    token = tokens.issue(userId).value();
  }

  @Test
  void deletesAccountAndRelatedDataInOneTransaction() throws Exception {
    MvcResult result =
        mvc.perform(deleteAccount("{\"confirm\":true}"))
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.deleted_at").isString())
            .andExpect(jsonPath("$.feed_cleanup_deadline").isString())
            .andReturn();

    var body = json.readTree(result.getResponse().getContentAsString());
    Instant deletedAt = Instant.parse(body.get("deleted_at").asString());
    Instant cleanupDeadline = Instant.parse(body.get("feed_cleanup_deadline").asString());
    assertThat(cleanupDeadline).isEqualTo(deletedAt.plus(Duration.ofHours(24)));

    assertThat(count("profiles.profiles", "user_id = :id", userId)).isZero();
    assertThat(count("goals.goals", "user_id = :id", userId)).isZero();
    assertThat(count("goals.reflections", "goal_id = :id", goalId)).isZero();
    assertThat(count("feed.publications", "author_id = :id", userId)).isZero();
    assertThat(count("feed.reactions", "user_id = :id", userId)).isZero();
    assertThat(count("notifications.reminders", "user_id = :id", userId)).isZero();
    assertThat(count("notifications.notifications", "user_id = :id", userId)).isZero();
    assertThat(count("notifications.settings", "user_id = :id", userId)).isZero();
    assertThat(count("identity.sessions", "user_id = :id", userId)).isZero();
    assertThat(count("identity.email_confirmation_codes", "user_id = :id", userId)).isZero();
    assertThat(count("identity.password_reset_requests", "user_id = :id", userId)).isZero();
    assertThat(countByEmail("identity.auth_rate_attempts", "subject = :email", userEmail()))
        .isZero();
    assertThat(countByEmail("identity.password_recovery_events", "email = :email", userEmail()))
        .isZero();

    assertThat(
            db.sql("select deleted_at from identity.users where id = :id")
                .param("id", userId)
                .query(java.time.OffsetDateTime.class)
                .optional())
        .isPresent();

    assertThat(
            db.sql(
                    """
                    select count(*) from feed.projection_deletions
                    where publication_id = :id and reason = 'account_deleted'
                    """)
                .param("id", publicationId)
                .query(Integer.class)
                .single())
        .isEqualTo(1);
  }

  @Test
  void otherUsersDataIsNotDeleted() throws Exception {
    mvc.perform(deleteAccount("{\"confirm\":true}")).andExpect(status().isAccepted());

    assertThat(count("profiles.profiles", "user_id = :id", otherUserId)).isEqualTo(1);
    assertThat(count("goals.goals", "user_id = :id", otherUserId)).isEqualTo(1);
    assertThat(count("feed.publications", "author_id = :id", otherUserId)).isEqualTo(1);
    assertThat(count("notifications.reminders", "user_id = :id", otherUserId)).isZero();
    assertThat(
            db.sql(
                    """
                    select count(*) from feed.projection_deletions
                    where publication_id = :id and reason = 'account_deleted'
                    """)
                .param("id", otherPublicationId)
                .query(Integer.class)
                .single())
        .isZero();
  }

  @Test
  void deletedAccountLosesAccessImmediately() throws Exception {
    mvc.perform(deleteAccount("{\"confirm\":true}")).andExpect(status().isAccepted());

    mvc.perform(
            get("/api/v1/identity/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

    mvc.perform(
            get("/api/v1/profiles/{id}", userId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("PROFILE_NOT_FOUND"));
  }

  @Test
  void deletedAccountCannotCreateGoalsWithAnUnexpiredToken() throws Exception {
    mvc.perform(deleteAccount("{\"confirm\":true}")).andExpect(status().isAccepted());

    mvc.perform(
            post("/api/v1/goals")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {
                      "title": "Проверка удаления",
                      "goal_text": "Проверить доступ",
                      "path_text": "Создать цель",
                      "expected_result": "Доступ отклонён",
                      "planned_end_at": "2099-01-01T00:00:00Z"
                    }
                    """))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
  }

  @Test
  void deleteRequiresConfirmation() throws Exception {
    mvc.perform(deleteAccount("{}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("CONFIRM_REQUIRED"));

    mvc.perform(deleteAccount("{\"confirm\":false}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("CONFIRM_REQUIRED"));

    mvc.perform(deleteAccount(""))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("CONFIRM_REQUIRED"));

    mvc.perform(delete(ME).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("CONFIRM_REQUIRED"));

    assertThat(count("profiles.profiles", "user_id = :id", userId)).isEqualTo(1);
    assertThat(count("goals.goals", "user_id = :id", userId)).isEqualTo(1);
  }

  @Test
  void malformedBodyReturnsInvalidRequest() throws Exception {
    mvc.perform(deleteAccount("{"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

    mvc.perform(deleteAccount("{\"confirm\":\"true\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

    assertThat(count("profiles.profiles", "user_id = :id", userId)).isEqualTo(1);
  }

  @Test
  void deleteRequiresAuthentication() throws Exception {
    mvc.perform(delete(ME).contentType(MediaType.APPLICATION_JSON).content("{\"confirm\":true}"))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"))
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

    assertThat(count("profiles.profiles", "user_id = :id", userId)).isEqualTo(1);
  }

  @Test
  void repeatedDeleteWithoutKeyReturnsUnauthorized() throws Exception {
    mvc.perform(deleteAccount("{\"confirm\":true}")).andExpect(status().isAccepted());
    mvc.perform(deleteAccount("{\"confirm\":true}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
  }

  @Test
  void repeatedDeleteWithKeyReplaysAcceptedResponse() throws Exception {
    UUID sessionId =
        db.sql("select id from identity.sessions where user_id = :id")
            .param("id", userId)
            .query(UUID.class)
            .single();
    token = tokens.issue(userId, sessionId).value();
    MvcResult first =
        mvc.perform(
                deleteAccount("{\"confirm\":true}").header("Idempotency-Key", "delete-account-1"))
            .andExpect(status().isAccepted())
            .andReturn();
    MvcResult second =
        mvc.perform(
                deleteAccount("{\"confirm\":true}").header("Idempotency-Key", "delete-account-1"))
            .andExpect(status().isAccepted())
            .andReturn();

    assertThat(second.getResponse().getContentAsString())
        .isEqualTo(first.getResponse().getContentAsString());
    assertThat(
            db.sql(
                    """
                    select count(*) from feed.projection_deletions
                    where publication_id = :id and reason = 'account_deleted'
                    """)
                .param("id", publicationId)
                .query(Integer.class)
                .single())
        .isEqualTo(1);
  }

  private MockHttpServletRequestBuilder deleteAccount(String body) {
    return delete(ME)
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body);
  }

  private String userEmail() {
    return userId + "@example.com";
  }

  private int count(String table, String condition, UUID id) {
    return db.sql("select count(*) from " + table + " where " + condition)
        .param("id", id)
        .query(Integer.class)
        .single();
  }

  private int countByEmail(String table, String condition, String email) {
    return db.sql("select count(*) from " + table + " where " + condition)
        .param("email", email)
        .query(Integer.class)
        .single();
  }

  private void insertUser(UUID id) {
    db.sql(
            """
            insert into identity.users (id, email, password_hash, email_confirmed_at)
            values (:id, :email, 'hash', now())
            """)
        .param("id", id)
        .param("email", id + "@example.com")
        .update();
  }

  private void insertProfile(UUID id, String nickname) {
    db.sql(
            """
            insert into profiles.profiles (user_id, nickname)
            values (:id, :nickname)
            """)
        .param("id", id)
        .param("nickname", nickname)
        .update();
  }

  private void insertGoal(UUID id, UUID ownerId) {
    db.sql(
            """
            insert into goals.goals
                (id, user_id, title, goal_text, path_text, expected_result, status,
                 planned_end_at, completed_at)
            values
                (:id, :userId, 'Completed goal', 'Goal text', 'Path text', 'Expected result',
                 cast('completed' as goals.goal_status), now() + interval '30 days', now())
            """)
        .param("id", id)
        .param("userId", ownerId)
        .update();
    db.sql(
            """
            insert into goals.reflections (goal_id, result, fact_text, self_score, reflected_at)
            values (:goalId, cast('came_true' as goals.reflection_result), null,
                    cast(8 as smallint), now())
            """)
        .param("goalId", id)
        .update();
  }

  private UUID insertPublication(UUID goalId, UUID authorId) {
    return db.sql(
            """
            insert into feed.publications (goal_id, author_id, visibility)
            values (:goalId, :authorId, 'visible')
            returning id
            """)
        .param("goalId", goalId)
        .param("authorId", authorId)
        .query(UUID.class)
        .single();
  }

  private void insertReaction(UUID publicationId, UUID id) {
    db.sql(
            """
            insert into feed.reactions (publication_id, user_id, reaction)
            values (:publicationId, :userId, 'support')
            """)
        .param("publicationId", publicationId)
        .param("userId", id)
        .update();
  }

  private void insertReminder(UUID goalId, UUID id) {
    db.sql(
            """
            insert into notifications.reminders (goal_id, user_id, enabled, scheduled_at)
            values (:goalId, :userId, true, now() + interval '2 days')
            """)
        .param("goalId", goalId)
        .param("userId", id)
        .update();
  }

  private void insertNotification(UUID goalId, UUID id) {
    db.sql(
            """
            insert into notifications.notifications (goal_id, user_id, scheduled_at)
            values (:goalId, :userId, now())
            """)
        .param("goalId", goalId)
        .param("userId", id)
        .update();
  }

  private void insertSession(UUID id) {
    db.sql(
            """
            insert into identity.sessions (user_id, refresh_token_hash, expires_at)
            values (:userId, :hash, now() + interval '30 days')
            """)
        .param("userId", id)
        .param("hash", "session-" + id)
        .update();
  }

  private void insertEmailConfirmationCode(UUID id) {
    db.sql(
            """
            insert into identity.email_confirmation_codes (user_id, code_hash, expires_at)
            values (:userId, 'code-hash', now() + interval '10 minutes')
            """)
        .param("userId", id)
        .update();
  }

  private void insertPasswordResetRequest(UUID id) {
    db.sql(
            """
            insert into identity.password_reset_requests (user_id, code_hash, expires_at)
            values (:userId, 'code-hash', now() + interval '10 minutes')
            """)
        .param("userId", id)
        .update();
  }

  private void insertNotificationSettings(UUID id) {
    db.sql(
            """
            insert into notifications.settings (user_id)
            values (:userId)
            """)
        .param("userId", id)
        .update();
  }

  private void insertAuthRateAttempt(UUID id) {
    db.sql(
            """
            insert into identity.auth_rate_attempts (bucket, subject, expires_at)
            values ('login', :email, now() + interval '1 minute')
            """)
        .param("email", id + "@example.com")
        .update();
  }
}
