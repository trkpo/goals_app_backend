package ru.trkpo.goals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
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
import org.springframework.test.web.servlet.MvcResult;
import ru.trkpo.goals.identity.service.AccessTokens;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class GoalsStatusTests {

  private static final String GOALS = "/api/v1/goals";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient db;
  @Autowired private AccessTokens tokens;

  private UUID userId;
  private UUID otherUserId;
  private UUID draftGoalId;
  private UUID activeGoalId;
  private UUID completedGoalId;
  private UUID otherGoalId;
  private String token;

  @BeforeEach
  void setUp() {
    userId = UUID.randomUUID();
    otherUserId = UUID.randomUUID();
    draftGoalId = UUID.randomUUID();
    activeGoalId = UUID.randomUUID();
    completedGoalId = UUID.randomUUID();
    otherGoalId = UUID.randomUUID();
    insertUser(userId);
    insertUser(otherUserId);
    insertGoal(draftGoalId, userId, "Draft goal", "draft", null, false);
    insertGoal(activeGoalId, userId, "Active goal", "active", null, false);
    insertGoal(
        completedGoalId,
        userId,
        "Completed goal",
        "completed",
        OffsetDateTime.now(ZoneOffset.UTC),
        true);
    insertGoal(otherGoalId, otherUserId, "Other active goal", "active", null, false);
    token = tokens.issue(userId).value();
  }

  @Test
  void draftToActiveUpdatesStatus() throws Exception {
    mvc.perform(statusRequest(draftGoalId, "{\"status\":\"active\"}"))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.ETAG, "\"2\""))
        .andExpect(jsonPath("$.status").value("active"))
        .andExpect(jsonPath("$.updated_at").exists())
        .andExpect(jsonPath("$.reflection").value(nullValue()));
  }

  @Test
  void activeToCompletedStoresReflection() throws Exception {
    mvc.perform(
            statusRequest(
                activeGoalId,
                """
                {"status":"completed","reflection":{"result":"partially",
                 "fact_text":"Almost finished","self_score":8,"publish_to_feed":false}}
                """))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("completed"))
        .andExpect(jsonPath("$.reflection.result").value("partially"))
        .andExpect(jsonPath("$.reflection.fact_text").value("Almost finished"))
        .andExpect(jsonPath("$.reflection.self_score").value(8))
        .andExpect(jsonPath("$.reflection.publication_id").value(nullValue()));
  }

  @Test
  void activeToCompletedCanPublishToFeed() throws Exception {
    mvc.perform(
            statusRequest(
                activeGoalId,
                """
                {"status":"completed","reflection":{"result":"came_true",
                 "self_score":9,"publish_to_feed":true}}
                """))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.reflection.publication_id").isString());

    assertThat(
            db.sql("select count(*) from feed.publications where goal_id = :goalId")
                .param("goalId", activeGoalId)
                .query(Integer.class)
                .single())
        .isEqualTo(1);
  }

  @Test
  void completionRequiresReflection() throws Exception {
    mvc.perform(statusRequest(activeGoalId, "{\"status\":\"completed\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("REFLECTION_REQUIRED"));
  }

  @Test
  void invalidTransitionIsRejected() throws Exception {
    mvc.perform(
            statusRequest(
                draftGoalId,
                """
                {"status":"completed","reflection":{"result":"came_true",
                 "self_score":5,"publish_to_feed":false}}
                """))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("INVALID_STATUS_TRANSITION"));
  }

  @Test
  void completedGoalCannotRewriteReflection() throws Exception {
    mvc.perform(
            statusRequest(
                completedGoalId,
                """
                {"status":"completed","reflection":{"result":"came_true",
                 "self_score":5,"publish_to_feed":false}}
                """))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("REFLECTION_LOCKED"));
  }

  @Test
  void failedResultRequiresFactText() throws Exception {
    mvc.perform(
            statusRequest(
                activeGoalId,
                """
                {"status":"completed","reflection":{"result":"failed",
                 "self_score":5,"publish_to_feed":false}}
                """))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("FACT_REQUIRED"))
        .andExpect(jsonPath("$.field").value("reflection.fact_text"));
  }

  @Test
  void selfScoreMustBeInRange() throws Exception {
    mvc.perform(
            statusRequest(
                activeGoalId,
                """
                {"status":"completed","reflection":{"result":"came_true",
                 "self_score":11,"publish_to_feed":false}}
                """))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("INVALID_SCORE"))
        .andExpect(jsonPath("$.field").value("reflection.self_score"));
  }

  @Test
  void activeStatusWithReflectionIsRejected() throws Exception {
    mvc.perform(
            statusRequest(
                draftGoalId,
                """
                {"status":"active","reflection":{"result":"came_true","self_score":5}}
                """))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
        .andExpect(jsonPath("$.field").value("reflection"));
  }

  @Test
  void otherUsersGoalCannotChangeStatus() throws Exception {
    mvc.perform(
            statusRequest(
                otherGoalId,
                """
                {"status":"completed","reflection":{"result":"came_true","self_score":5}}
                """))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
  }

  @Test
  void repeatedCompletionWithSameKeyReplaysResult() throws Exception {
    String body =
        """
        {"status":"completed","reflection":{"result":"came_true",
         "self_score":9,"publish_to_feed":true}}
        """;
    MvcResult first =
        mvc.perform(statusRequest(activeGoalId, body).header("Idempotency-Key", "complete-goal-1"))
            .andExpect(status().isOk())
            .andReturn();

    mvc.perform(statusRequest(activeGoalId, body).header("Idempotency-Key", "complete-goal-1"))
        .andExpect(status().isOk())
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                .bytes(first.getResponse().getContentAsByteArray()));

    assertThat(
            db.sql("select count(*) from goals.reflections where goal_id = :goalId")
                .param("goalId", activeGoalId)
                .query(Integer.class)
                .single())
        .isEqualTo(1);
    assertThat(
            db.sql("select count(*) from feed.publications where goal_id = :goalId")
                .param("goalId", activeGoalId)
                .query(Integer.class)
                .single())
        .isEqualTo(1);
  }

  private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder statusRequest(
      UUID goalId, String body) {
    return patch(GOALS + "/{goalId}/status", goalId)
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body);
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

  private void insertGoal(
      UUID id,
      UUID ownerId,
      String title,
      String status,
      OffsetDateTime completedAt,
      boolean withReflection) {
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
        .param("status", status)
        .param("completedAt", completedAt)
        .update();
    if (withReflection) {
      db.sql(
              """
              insert into goals.reflections (goal_id, result, fact_text, self_score, reflected_at)
              values (:goalId, cast('partially' as goals.reflection_result),
                      'Existing fact', cast(7 as smallint), now())
              """)
          .param("goalId", id)
          .update();
    }
  }
}
