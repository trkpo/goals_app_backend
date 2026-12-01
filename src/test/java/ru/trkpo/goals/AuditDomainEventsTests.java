package ru.trkpo.goals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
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
import tools.jackson.databind.json.JsonMapper;

/** Запись событий журнала доменных операций (NF_Obs_1, задача #59). */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class AuditDomainEventsTests {

  private static final String GOALS = "/api/v1/goals";
  private static final String AUTH = "/api/v1/identity/auth";
  private static final String PASSWORD = "Secret123";
  private static final String PASSWORD_HASH =
      "$2b$10$5HLiXh17mUeQIOJOpqppvu3MLOIBZa6DdWGvZ3WXULgWPHn7kNOf.";
  private static final String CREATE_BODY =
      """
      {"title":"Audit goal","goal_text":"Goal text","path_text":"Path text",
       "expected_result":"Expected result","planned_end_at":"2030-01-01T00:00:00Z"}
      """;

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient db;
  @Autowired private JsonMapper json;
  @Autowired private AccessTokens tokens;

  private UUID userId;
  private String token;

  @BeforeEach
  void setUp() {
    userId = UUID.randomUUID();
    insertUser(userId, "hash");
    token = tokens.issue(userId).value();
  }

  @Test
  void createGoalWritesCreateEvent() throws Exception {
    MvcResult result =
        mvc.perform(
                post(GOALS)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(CREATE_BODY))
            .andExpect(status().isCreated())
            .andReturn();
    UUID goalId =
        UUID.fromString(
            json.readTree(result.getResponse().getContentAsString()).get("goal_id").asString());

    assertThat(countEvents(goalId)).isEqualTo(1);
    assertThat(operation(goalId)).isEqualTo("create");
    assertThat(entityType(goalId)).isEqualTo("goal");
    assertThat(eventUserId(goalId)).isEqualTo(userId);
    var payload = json.readTree(payload(goalId));
    assertThat(payload.get("status").asString()).isEqualTo("draft");
    assertThat(payload.has("title")).isFalse();
    assertThat(payload(goalId)).doesNotContain("Audit goal");
  }

  @Test
  void updateGoalWritesOnlyChangedFieldNames() throws Exception {
    UUID goalId = insertGoal(userId, "draft");
    mvc.perform(
            patch(GOALS + "/{goalId}", goalId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.IF_MATCH, "\"1\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"Updated title\"}"))
        .andExpect(status().isOk());

    assertThat(countEvents(goalId)).isEqualTo(1);
    assertThat(operation(goalId)).isEqualTo("update");
    var payload = json.readTree(payload(goalId));
    assertThat(payload.get("fields").isArray()).isTrue();
    assertThat(payload.get("fields").get(0).asString()).isEqualTo("title");
    assertThat(payload.get("fields").size()).isEqualTo(1);
    assertThat(payload.has("title")).isFalse();
    assertThat(payload(goalId)).doesNotContain("Updated title");
  }

  @Test
  void payloadNeverContainsUserText() throws Exception {
    String body =
        """
        {"title":"Secret title marker","goal_text":"Secret plan marker",
         "path_text":"Secret path marker","expected_result":"Secret result marker",
         "planned_end_at":"2030-01-01T00:00:00Z"}
        """;
    MvcResult result =
        mvc.perform(
                post(GOALS)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
            .andExpect(status().isCreated())
            .andReturn();
    UUID goalId =
        UUID.fromString(
            json.readTree(result.getResponse().getContentAsString()).get("goal_id").asString());

    mvc.perform(
            patch(GOALS + "/{goalId}", goalId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.IF_MATCH, "\"1\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"title":"New secret marker","goal_text":"New plan marker",
                     "path_text":"New path marker","expected_result":"New result marker"}
                    """))
        .andExpect(status().isOk());

    var payloads =
        db.sql("select payload::text from audit.events where entity_id = :id")
            .param("id", goalId)
            .query(String.class)
            .list();
    assertThat(payloads).hasSize(2);
    for (String payload : payloads) {
      assertThat(payload)
          .doesNotContain(
              "Secret title marker",
              "Secret plan marker",
              "Secret path marker",
              "Secret result marker",
              "New secret marker",
              "New plan marker",
              "New path marker",
              "New result marker");
    }
  }

  @Test
  void draftToActiveWritesStatusEvent() throws Exception {
    UUID goalId = insertGoal(userId, "draft");
    mvc.perform(statusRequest(goalId, "{\"status\":\"active\"}")).andExpect(status().isOk());

    assertThat(countEvents(goalId)).isEqualTo(1);
    assertThat(operation(goalId)).isEqualTo("update");
    assertThat(json.readTree(payload(goalId)).get("status").asString()).isEqualTo("active");
  }

  @Test
  void completionWithPublicationWritesGoalAndPostEvents() throws Exception {
    UUID goalId = insertGoal(userId, "active");
    mvc.perform(
            statusRequest(
                goalId,
                """
                {"status":"completed","reflection":{"result":"came_true",
                 "self_score":9,"publish_to_feed":true}}
                """))
        .andExpect(status().isOk());

    assertThat(countEvents(goalId)).isEqualTo(1);
    assertThat(operation(goalId)).isEqualTo("update");
    assertThat(json.readTree(payload(goalId)).get("status").asString()).isEqualTo("completed");

    UUID publicationId = publicationId(goalId);
    assertThat(countEvents(publicationId)).isEqualTo(1);
    assertThat(entityType(publicationId)).isEqualTo("post");
    assertThat(operation(publicationId)).isEqualTo("create");
    assertThat(json.readTree(payload(publicationId)).get("goal_id").asString())
        .isEqualTo(goalId.toString());
  }

  @Test
  void deleteGoalWritesPostAndGoalDeleteEvents() throws Exception {
    UUID goalId = insertGoal(userId, "completed");
    insertReflection(goalId);
    insertPublication(goalId, userId);
    UUID publicationId = publicationId(goalId);

    mvc.perform(
            delete(GOALS + "/{goalId}", goalId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"confirm\":true}"))
        .andExpect(status().isNoContent());

    assertThat(countEvents(goalId)).isEqualTo(1);
    assertThat(operation(goalId)).isEqualTo("delete");
    assertThat(countEvents(publicationId)).isEqualTo(1);
    assertThat(entityType(publicationId)).isEqualTo("post");
    assertThat(operation(publicationId)).isEqualTo("delete");
    assertThat(json.readTree(payload(publicationId)).get("goal_id").asString())
        .isEqualTo(goalId.toString());
  }

  @Test
  void failedPublicationRollsBackAuditEvents() throws Exception {
    UUID goalId = insertGoal(userId, "active");
    insertPublication(goalId, userId);

    mvc.perform(
            statusRequest(
                goalId,
                """
                {"status":"completed","reflection":{"result":"came_true",
                 "self_score":9,"publish_to_feed":true}}
                """))
        .andExpect(status().isInternalServerError());

    assertThat(goalStatus(goalId)).isEqualTo("active");
    assertThat(countEvents(goalId)).isZero();
    assertThat(
            db.sql(
                    "select count(*) from audit.events where entity_type = 'post' and payload->>'goal_id' = :goalId")
                .param("goalId", goalId.toString())
                .query(Integer.class)
                .single())
        .isZero();
  }

  @Test
  void idempotentReplayDoesNotDuplicateEvent() throws Exception {
    MvcResult first =
        mvc.perform(
                post(GOALS)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .header("Idempotency-Key", "audit-create-1")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(CREATE_BODY))
            .andExpect(status().isCreated())
            .andReturn();
    UUID goalId =
        UUID.fromString(
            json.readTree(first.getResponse().getContentAsString()).get("goal_id").asString());

    mvc.perform(
            post(GOALS)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("Idempotency-Key", "audit-create-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(CREATE_BODY))
        .andExpect(status().isCreated());

    assertThat(countEvents(goalId)).isEqualTo(1);
  }

  @Test
  void eventsSurviveAccountDeletion() throws Exception {
    MvcResult result =
        mvc.perform(
                post(GOALS)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(CREATE_BODY))
            .andExpect(status().isCreated())
            .andReturn();
    UUID goalId =
        UUID.fromString(
            json.readTree(result.getResponse().getContentAsString()).get("goal_id").asString());

    db.sql("delete from identity.users where id = :id").param("id", userId).update();

    assertThat(countEvents(goalId)).isEqualTo(1);
    assertThat(eventUserId(goalId)).isEqualTo(userId);
  }

  @Test
  void appendOnlyTriggerBlocksUpdateAndDelete() {
    UUID eventId = UUID.randomUUID();
    db.sql(
            """
            insert into audit.events (id, entity_type, entity_id, operation, user_id)
            values (:id, 'goal', :entityId, 'create', :userId)
            """)
        .param("id", eventId)
        .param("entityId", UUID.randomUUID())
        .param("userId", userId)
        .update();

    assertThatThrownBy(
            () ->
                db.sql("update audit.events set operation = 'delete' where id = :id")
                    .param("id", eventId)
                    .update())
        .hasMessageContaining("append-only");
    assertThatThrownBy(
            () -> db.sql("delete from audit.events where id = :id").param("id", eventId).update())
        .hasMessageContaining("append-only");
  }

  @Test
  void loginWritesSessionCreateEvent() throws Exception {
    UUID loginUserId = UUID.randomUUID();
    insertUser(loginUserId, PASSWORD_HASH);
    String email = loginUserId + "@example.com";

    mvc.perform(login(email)).andExpect(status().isOk());

    UUID sessionId =
        db.sql("select id from identity.sessions where user_id = :userId")
            .param("userId", loginUserId)
            .query(UUID.class)
            .single();
    assertThat(countEvents(sessionId)).isEqualTo(1);
    assertThat(entityType(sessionId)).isEqualTo("session");
    assertThat(operation(sessionId)).isEqualTo("create");
    assertThat(eventUserId(sessionId)).isEqualTo(loginUserId);
    assertThat(payload(sessionId)).isEqualTo("{}");
  }

  @Test
  void refreshWritesRotationEvents() throws Exception {
    UUID loginUserId = UUID.randomUUID();
    insertUser(loginUserId, PASSWORD_HASH);
    String email = loginUserId + "@example.com";

    MvcResult login = mvc.perform(login(email)).andExpect(status().isOk()).andReturn();
    String refresh = refreshCookie(login);
    UUID previousId =
        db.sql("select id from identity.sessions where user_id = :userId")
            .param("userId", loginUserId)
            .query(UUID.class)
            .single();

    mvc.perform(post(AUTH + "/refresh").cookie(new Cookie("refresh_token", refresh)))
        .andExpect(status().isOk());

    UUID replacementId =
        db.sql("select replaced_by_id from identity.sessions where id = :id")
            .param("id", previousId)
            .query(UUID.class)
            .single();
    assertThat(countEvents(replacementId)).isEqualTo(1);
    assertThat(operation(replacementId)).isEqualTo("create");
    // У прежнего сеанса два события: create при входе и update при ротации.
    assertThat(countEvents(previousId)).isEqualTo(2);
    assertThat(json.readTree(payload(previousId, "update")).get("replaced_by_id").asString())
        .isEqualTo(replacementId.toString());
  }

  private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder login(
      String email) {
    return post(AUTH + "/login")
        .contentType(MediaType.APPLICATION_JSON)
        .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}");
  }

  private static String refreshCookie(MvcResult result) {
    String setCookie = result.getResponse().getHeader(HttpHeaders.SET_COOKIE);
    assertThat(setCookie).isNotNull();
    String firstPair = setCookie.split(";")[0];
    return firstPair.substring(firstPair.indexOf('=') + 1);
  }

  private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder statusRequest(
      UUID goalId, String body) {
    return patch(GOALS + "/{goalId}/status", goalId)
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body);
  }

  private int countEvents(UUID entityId) {
    return db.sql("select count(*) from audit.events where entity_id = :id")
        .param("id", entityId)
        .query(Integer.class)
        .single();
  }

  private String operation(UUID entityId) {
    return db.sql("select operation::text from audit.events where entity_id = :id")
        .param("id", entityId)
        .query(String.class)
        .single();
  }

  private String entityType(UUID entityId) {
    return db.sql("select entity_type::text from audit.events where entity_id = :id")
        .param("id", entityId)
        .query(String.class)
        .single();
  }

  private UUID eventUserId(UUID entityId) {
    return db.sql("select user_id from audit.events where entity_id = :id")
        .param("id", entityId)
        .query(UUID.class)
        .single();
  }

  private String payload(UUID entityId) {
    return db.sql("select payload::text from audit.events where entity_id = :id")
        .param("id", entityId)
        .query(String.class)
        .single();
  }

  private String payload(UUID entityId, String operation) {
    return db.sql(
            """
            select payload::text from audit.events
            where entity_id = :id and operation = cast(:operation as audit.operation_type)
            """)
        .param("id", entityId)
        .param("operation", operation)
        .query(String.class)
        .single();
  }

  private UUID publicationId(UUID goalId) {
    return db.sql("select id from feed.publications where goal_id = :goalId")
        .param("goalId", goalId)
        .query(UUID.class)
        .single();
  }

  private String goalStatus(UUID goalId) {
    return db.sql("select status::text from goals.goals where id = :goalId")
        .param("goalId", goalId)
        .query(String.class)
        .single();
  }

  private void insertUser(UUID id, String passwordHash) {
    db.sql(
            """
            insert into identity.users (id, email, password_hash, email_confirmed_at)
            values (:id, :email, :hash, now())
            """)
        .param("id", id)
        .param("email", id + "@example.com")
        .param("hash", passwordHash)
        .update();
  }

  private UUID insertGoal(UUID ownerId, String status) {
    UUID id = UUID.randomUUID();
    db.sql(
            """
            insert into goals.goals
                (id, user_id, title, goal_text, path_text, expected_result, status,
                 planned_end_at, completed_at, version)
            values
                (:id, :userId, 'Audit goal', 'Goal text', 'Path text', 'Expected result',
                 cast(:status as goals.goal_status), now() + interval '30 days',
                 case when :status = 'completed' then now() else null end, 1)
            """)
        .param("id", id)
        .param("userId", ownerId)
        .param("status", status)
        .update();
    return id;
  }

  private void insertReflection(UUID goalId) {
    db.sql(
            """
            insert into goals.reflections (goal_id, result, fact_text, self_score, reflected_at)
            values (:goalId, cast('partially' as goals.reflection_result),
                    'Existing fact', cast(7 as smallint), now())
            """)
        .param("goalId", goalId)
        .update();
  }

  private void insertPublication(UUID goalId, UUID authorId) {
    db.sql(
            """
            insert into feed.publications (goal_id, author_id, published_at, created_at, updated_at)
            values (:goalId, :authorId, now(), now(), now())
            """)
        .param("goalId", goalId)
        .param("authorId", authorId)
        .update();
  }
}
