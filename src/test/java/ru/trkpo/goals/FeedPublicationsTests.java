package ru.trkpo.goals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import ru.trkpo.goals.identity.service.AccessTokens;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class FeedPublicationsTests {

  private static final String PUBLICATIONS = "/api/v1/feed/publications";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient db;
  @Autowired private AccessTokens tokens;

  private UUID ownerId;
  private UUID otherId;
  private String ownerToken;
  private String otherToken;

  @BeforeEach
  void setUp() {
    db.sql("delete from feed.reactions").update();
    db.sql("delete from feed.projection_deletions").update();
    db.sql("delete from feed.publications").update();

    ownerId = insertUser();
    otherId = insertUser();
    ownerToken = tokens.issue(ownerId).value();
    otherToken = tokens.issue(otherId).value();
  }

  @Test
  void createsPublicationForCompletedGoalWithReflection() throws Exception {
    UUID goalId = insertGoal(ownerId, "completed", true, "Expected result");

    mvc.perform(createRequest(goalId))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.publication_id").isString())
        .andExpect(jsonPath("$.goal_id").value(goalId.toString()))
        .andExpect(jsonPath("$.status").value("visible"))
        .andExpect(jsonPath("$.expected_result").value("Expected result"));

    assertThat(publicationCount(goalId)).isEqualTo(1);
  }

  @Test
  void repeatedCreateWithSameKeyDoesNotDuplicatePublication() throws Exception {
    UUID goalId = insertGoal(ownerId, "completed", true, "Expected result");

    mvc.perform(createRequest(goalId).header("Idempotency-Key", "publication-create-1"))
        .andExpect(status().isCreated());
    mvc.perform(createRequest(goalId).header("Idempotency-Key", "publication-create-1"))
        .andExpect(status().isCreated());

    assertThat(publicationCount(goalId)).isEqualTo(1);
  }

  @Test
  void repeatedCreateWithoutKeyReturnsAlreadyPublished() throws Exception {
    UUID goalId = insertGoal(ownerId, "completed", true, "Expected result");

    mvc.perform(createRequest(goalId)).andExpect(status().isCreated());
    mvc.perform(createRequest(goalId))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("ALREADY_PUBLISHED"));
  }

  @Test
  void nonCompletedGoalCannotBePublished() throws Exception {
    UUID draftGoalId = insertGoal(ownerId, "draft", false, "Expected result");
    UUID activeGoalId = insertGoal(ownerId, "active", false, "Expected result");

    mvc.perform(createRequest(draftGoalId))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("DRAFT_NOT_PUBLISHABLE"));
    mvc.perform(createRequest(activeGoalId))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("DRAFT_NOT_PUBLISHABLE"));
  }

  @Test
  void completedGoalWithoutReflectionCannotBePublished() throws Exception {
    UUID goalId = insertGoal(ownerId, "completed", false, "Expected result");

    mvc.perform(createRequest(goalId))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("REFLECTION_REQUIRED"));
  }

  @Test
  void otherUsersGoalCannotBePublished() throws Exception {
    UUID goalId = insertGoal(otherId, "completed", true, "Expected result");

    mvc.perform(createRequest(goalId))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
  }

  @Test
  void ownerCanHideAndShowPublicationKeepingReactions() throws Exception {
    UUID goalId = insertGoal(ownerId, "completed", true, "Expected result");
    UUID publicationId = insertPublication(goalId, ownerId);
    UUID reactorId = insertUser();
    insertReaction(publicationId, reactorId);

    mvc.perform(visibilityRequest(ownerToken, publicationId, "hidden"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.publication_id").value(publicationId.toString()))
        .andExpect(jsonPath("$.status").value("hidden"));

    assertThat(visibility(publicationId)).isEqualTo("hidden");
    assertThat(reactionCount(publicationId)).isEqualTo(1);

    mvc.perform(visibilityRequest(ownerToken, publicationId, "visible"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("visible"));
    assertThat(visibility(publicationId)).isEqualTo("visible");
  }

  @Test
  void otherUserCannotChangeVisibilityOrDeletePublication() throws Exception {
    UUID goalId = insertGoal(ownerId, "completed", true, "Expected result");
    UUID publicationId = insertPublication(goalId, ownerId);

    mvc.perform(visibilityRequest(otherToken, publicationId, "hidden"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    mvc.perform(deleteRequest(otherToken, publicationId, null))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));

    assertThat(publicationCount(goalId)).isEqualTo(1);
  }

  @Test
  void invalidVisibilityIsRejected() throws Exception {
    UUID goalId = insertGoal(ownerId, "completed", true, "Expected result");
    UUID publicationId = insertPublication(goalId, ownerId);

    mvc.perform(
            patch(PUBLICATIONS + "/{id}", publicationId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"visibility\":\"unknown\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
        .andExpect(jsonPath("$.field").value("visibility"));
  }

  @Test
  void deletesPublicationReactionsAndWritesProjectionSignal() throws Exception {
    UUID goalId = insertGoal(ownerId, "completed", true, "Expected result");
    UUID publicationId = insertPublication(goalId, ownerId);
    insertReaction(publicationId, insertUser());

    mvc.perform(deleteRequest(ownerToken, publicationId, null)).andExpect(status().isNoContent());

    assertThat(publicationCount(goalId)).isZero();
    assertThat(reactionCount(publicationId)).isZero();
    assertThat(projectionSignalCount(publicationId)).isEqualTo(1);
    mvc.perform(deleteRequest(ownerToken, publicationId, null)).andExpect(status().isNotFound());
  }

  @Test
  void repeatedDeleteWithSameKeyReplaysNoContent() throws Exception {
    UUID goalId = insertGoal(ownerId, "completed", true, "Expected result");
    UUID publicationId = insertPublication(goalId, ownerId);

    mvc.perform(deleteRequest(ownerToken, publicationId, "publication-delete-1"))
        .andExpect(status().isNoContent());
    mvc.perform(deleteRequest(ownerToken, publicationId, "publication-delete-1"))
        .andExpect(status().isNoContent());

    assertThat(publicationCount(goalId)).isZero();
    assertThat(projectionSignalCount(publicationId)).isEqualTo(1);
  }

  private MockHttpServletRequestBuilder createRequest(UUID goalId) {
    return post(PUBLICATIONS)
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
        .contentType(MediaType.APPLICATION_JSON)
        .content("{\"goal_id\":\"" + goalId + "\"}");
  }

  private MockHttpServletRequestBuilder visibilityRequest(
      String token, UUID publicationId, String visibility) {
    return patch(PUBLICATIONS + "/{id}", publicationId)
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
        .contentType(MediaType.APPLICATION_JSON)
        .content("{\"visibility\":\"" + visibility + "\"}");
  }

  private MockHttpServletRequestBuilder deleteRequest(
      String token, UUID publicationId, String idempotencyKey) {
    MockHttpServletRequestBuilder request =
        delete(PUBLICATIONS + "/{id}", publicationId)
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
    if (idempotencyKey != null) {
      request.header("Idempotency-Key", idempotencyKey);
    }
    return request;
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

  private UUID insertGoal(UUID userId, String status, boolean withReflection, String expected) {
    UUID id = UUID.randomUUID();
    OffsetDateTime completedAt =
        "completed".equals(status) ? OffsetDateTime.now(ZoneOffset.UTC) : null;
    db.sql(
            """
            insert into goals.goals
                (id, user_id, title, goal_text, path_text, expected_result, status,
                 planned_end_at, completed_at, version)
            values
                (:id, :userId, 'Publication goal', 'Goal text', 'Path text', :expected,
                 cast(:status as goals.goal_status), now() + interval '30 days',
                 :completedAt, 1)
            """)
        .param("id", id)
        .param("userId", userId)
        .param("expected", expected)
        .param("status", status)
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
    return id;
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

  private int publicationCount(UUID goalId) {
    return db.sql("select count(*) from feed.publications where goal_id = :goalId")
        .param("goalId", goalId)
        .query(Integer.class)
        .single();
  }

  private int reactionCount(UUID publicationId) {
    return db.sql("select count(*) from feed.reactions where publication_id = :publicationId")
        .param("publicationId", publicationId)
        .query(Integer.class)
        .single();
  }

  private int projectionSignalCount(UUID publicationId) {
    return db.sql(
            "select count(*) from feed.projection_deletions where publication_id = :publicationId")
        .param("publicationId", publicationId)
        .query(Integer.class)
        .single();
  }

  private String visibility(UUID publicationId) {
    return db.sql("select visibility::text from feed.publications where id = :publicationId")
        .param("publicationId", publicationId)
        .query(String.class)
        .single();
  }
}
