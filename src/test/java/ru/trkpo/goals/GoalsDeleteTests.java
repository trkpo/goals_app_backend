package ru.trkpo.goals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import ru.trkpo.goals.identity.service.AccessTokens;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class GoalsDeleteTests {

  private static final String GOALS = "/api/v1/goals";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient db;
  @Autowired private AccessTokens tokens;

  private UUID userId;
  private UUID otherUserId;
  private UUID goalId;
  private UUID otherGoalId;
  private UUID publicationId;
  private String token;

  @BeforeEach
  void setUp() {
    userId = UUID.randomUUID();
    otherUserId = UUID.randomUUID();
    goalId = UUID.randomUUID();
    otherGoalId = UUID.randomUUID();
    insertUser(userId);
    insertUser(otherUserId);
    insertGoal(goalId, userId, "Goal to delete", true);
    insertGoal(otherGoalId, otherUserId, "Other goal", false);
    publicationId = insertPublication(goalId, userId);
    insertReaction(publicationId, otherUserId);
    insertReminder(goalId, userId);
    insertNotification(goalId, userId);
    token = tokens.issue(userId).value();
  }

  @Test
  void deleteRemovesGoalAndRelatedData() throws Exception {
    mvc.perform(deleteRequest(goalId, "{\"confirm\":true}")).andExpect(status().isNoContent());

    assertThat(count("goals.goals", "id = :id", goalId)).isZero();
    assertThat(count("goals.reflections", "goal_id = :id", goalId)).isZero();
    assertThat(count("feed.publications", "goal_id = :id", goalId)).isZero();
    assertThat(count("feed.reactions", "publication_id = :id", publicationId)).isZero();
    assertThat(count("notifications.reminders", "goal_id = :id", goalId)).isZero();
    assertThat(count("notifications.notifications", "goal_id = :id", goalId)).isZero();
    assertThat(count("goals.goals", "id = :id", otherGoalId)).isEqualTo(1);

    assertThat(
            db.sql(
                    "select count(*) from feed.projection_deletions "
                        + "where publication_id = :id and reason = 'goal_deleted'")
                .param("id", publicationId)
                .query(Integer.class)
                .single())
        .isEqualTo(1);
  }

  @Test
  void deleteRequiresConfirmation() throws Exception {
    mvc.perform(deleteRequest(goalId, "{}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("CONFIRM_REQUIRED"));

    mvc.perform(deleteRequest(goalId, "{\"confirm\":false}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("CONFIRM_REQUIRED"));

    mvc.perform(deleteRequest(goalId, ""))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("CONFIRM_REQUIRED"));

    assertThat(count("goals.goals", "id = :id", goalId)).isEqualTo(1);
  }

  @Test
  void malformedDeleteBodyReturnsInvalidRequest() throws Exception {
    mvc.perform(deleteRequest(goalId, "{"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

    mvc.perform(deleteRequest(goalId, "{\"confirm\":\"true\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

    assertThat(count("goals.goals", "id = :id", goalId)).isEqualTo(1);
  }

  @Test
  void otherUsersGoalCannotBeDeleted() throws Exception {
    mvc.perform(deleteRequest(otherGoalId, "{\"confirm\":true}"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));

    assertThat(count("goals.goals", "id = :id", otherGoalId)).isEqualTo(1);
  }

  @Test
  void repeatedDeleteWithoutKeyReturnsNotFound() throws Exception {
    mvc.perform(deleteRequest(goalId, "{\"confirm\":true}")).andExpect(status().isNoContent());
    mvc.perform(deleteRequest(goalId, "{\"confirm\":true}"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
  }

  @Test
  void repeatedDeleteWithKeyReplaysNoContent() throws Exception {
    mvc.perform(
            deleteRequest(goalId, "{\"confirm\":true}").header("Idempotency-Key", "delete-goal-1"))
        .andExpect(status().isNoContent());
    mvc.perform(
            deleteRequest(goalId, "{\"confirm\":true}").header("Idempotency-Key", "delete-goal-1"))
        .andExpect(status().isNoContent());

    assertThat(count("goals.goals", "id = :id", goalId)).isZero();
    assertThat(
            db.sql("select count(*) from feed.projection_deletions where publication_id = :id")
                .param("id", publicationId)
                .query(Integer.class)
                .single())
        .isEqualTo(1);
  }

  private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder deleteRequest(
      UUID id, String body) {
    return delete(GOALS + "/{id}", id)
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body);
  }

  private int count(String table, String condition, UUID id) {
    return db.sql("select count(*) from " + table + " where " + condition)
        .param("id", id)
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

  private void insertGoal(UUID id, UUID ownerId, String title, boolean withReflection) {
    OffsetDateTime completedAt = withReflection ? OffsetDateTime.now(ZoneOffset.UTC) : null;
    db.sql(
            """
            insert into goals.goals
                (id, user_id, title, goal_text, path_text, expected_result, status,
                 planned_end_at, completed_at, version)
            values
                (:id, :userId, :title, 'Goal text', 'Path text', 'Expected result',
                 cast(:status as goals.goal_status), now() + interval '30 days',
                 cast(:completedAt as timestamptz), 1)
            """)
        .param("id", id)
        .param("userId", ownerId)
        .param("title", title)
        .param("status", withReflection ? "completed" : "draft")
        .param("completedAt", completedAt)
        .update();
    if (withReflection) {
      db.sql(
              """
              insert into goals.reflections (goal_id, result, fact_text, self_score, reflected_at)
              values (:goalId, cast('came_true' as goals.reflection_result),
                      null, cast(8 as smallint), now())
              """)
          .param("goalId", id)
          .update();
    }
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

  private void insertReaction(UUID publicationId, UUID userId) {
    db.sql(
            """
            insert into feed.reactions (publication_id, user_id, reaction)
            values (:publicationId, :userId, 'support')
            """)
        .param("publicationId", publicationId)
        .param("userId", userId)
        .update();
  }

  private void insertReminder(UUID goalId, UUID userId) {
    db.sql(
            """
            insert into notifications.reminders (goal_id, user_id, enabled, scheduled_at)
            values (:goalId, :userId, true, now() + interval '2 days')
            """)
        .param("goalId", goalId)
        .param("userId", userId)
        .update();
  }

  private void insertNotification(UUID goalId, UUID userId) {
    db.sql(
            """
            insert into notifications.notifications (goal_id, user_id, scheduled_at)
            values (:goalId, :userId, now())
            """)
        .param("goalId", goalId)
        .param("userId", userId)
        .update();
  }
}
