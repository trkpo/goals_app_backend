package ru.trkpo.goals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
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
class FeedReactionsTests {

  private static final String REACTIONS = "/api/v1/feed/publications/{id}/reactions";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient db;
  @Autowired private AccessTokens tokens;

  private UUID viewerId;
  private UUID otherId;
  private String viewerToken;

  @BeforeEach
  void setUp() {
    db.sql("delete from feed.reactions").update();
    db.sql("delete from feed.projection_deletions").update();
    db.sql("delete from feed.publications").update();

    viewerId = insertUser();
    otherId = insertUser();
    viewerToken = tokens.issue(viewerId).value();
  }

  @Test
  void supportReactionReturnsCountsAndMyReaction() throws Exception {
    UUID publicationId = insertPublication(otherId);
    insertReaction(publicationId, insertUser(), "energy");

    mvc.perform(reactionRequest(publicationId, "support"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.publication_id").value(publicationId.toString()))
        .andExpect(jsonPath("$.my_reaction").value("support"))
        .andExpect(jsonPath("$.reactions.support").value(1))
        .andExpect(jsonPath("$.reactions.energy").value(1))
        .andExpect(jsonPath("$.reactions_total").value(2));

    assertThat(reactionType(publicationId, viewerId)).isEqualTo("support");
  }

  @Test
  void sameReactionTogglesOff() throws Exception {
    UUID publicationId = insertPublication(otherId);

    mvc.perform(reactionRequest(publicationId, "support")).andExpect(status().isOk());
    mvc.perform(reactionRequest(publicationId, "support"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.my_reaction").value(nullValue()))
        .andExpect(jsonPath("$.reactions.support").value(0))
        .andExpect(jsonPath("$.reactions_total").value(0));

    assertThat(reactionCount(publicationId, viewerId)).isZero();
  }

  @Test
  void anotherReactionReplacesThePreviousOne() throws Exception {
    UUID publicationId = insertPublication(otherId);

    mvc.perform(reactionRequest(publicationId, "support")).andExpect(status().isOk());
    mvc.perform(reactionRequest(publicationId, "energy"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.my_reaction").value("energy"))
        .andExpect(jsonPath("$.reactions.support").value(0))
        .andExpect(jsonPath("$.reactions.energy").value(1));

    assertThat(reactionType(publicationId, viewerId)).isEqualTo("energy");
    assertThat(reactionCount(publicationId, viewerId)).isEqualTo(1);
  }

  @Test
  void ownPublicationCannotBeReacted() throws Exception {
    UUID publicationId = insertPublication(viewerId);

    mvc.perform(reactionRequest(publicationId, "support"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("CANNOT_REACT_TO_OWN"));

    assertThat(reactionCount(publicationId, viewerId)).isZero();
  }

  @Test
  void invalidReactionIsRejected() throws Exception {
    UUID publicationId = insertPublication(otherId);

    mvc.perform(
            put(REACTIONS, publicationId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + viewerToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reaction\":\"star\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_REACTION"))
        .andExpect(jsonPath("$.field").value("reaction"));
  }

  @Test
  void missingPublicationReturnsNotFound() throws Exception {
    mvc.perform(reactionRequest(UUID.randomUUID(), "support"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
  }

  @Test
  void idempotentPutReplaysWithoutTogglingOff() throws Exception {
    UUID publicationId = insertPublication(otherId);

    mvc.perform(reactionRequest(publicationId, "support").header("Idempotency-Key", "reaction-1"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.my_reaction").value("support"));
    mvc.perform(reactionRequest(publicationId, "support").header("Idempotency-Key", "reaction-1"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.my_reaction").value("support"))
        .andExpect(jsonPath("$.reactions.support").value(1));

    assertThat(reactionCount(publicationId, viewerId)).isEqualTo(1);
  }

  @Test
  void deleteRemovesOnlyOwnReactionAndIsIdempotent() throws Exception {
    UUID publicationId = insertPublication(otherId);
    insertReaction(publicationId, viewerId, "support");
    insertReaction(publicationId, insertUser(), "energy");

    mvc.perform(delete(REACTIONS, publicationId).header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(status().isNoContent());

    assertThat(reactionCount(publicationId, viewerId)).isZero();
    assertThat(reactionCount(publicationId, insertReactionUser(publicationId))).isEqualTo(1);
    mvc.perform(delete(REACTIONS, publicationId).header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(status().isNoContent());
    mvc.perform(delete(REACTIONS, UUID.randomUUID()).header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(status().isNotFound());
  }

  private MockHttpServletRequestBuilder reactionRequest(UUID publicationId, String reaction) {
    return put(REACTIONS, publicationId)
        .header(HttpHeaders.AUTHORIZATION, auth())
        .contentType(MediaType.APPLICATION_JSON)
        .content("{\"reaction\":\"" + reaction + "\"}");
  }

  private String auth() {
    return "Bearer " + viewerToken;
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

  private UUID insertPublication(UUID authorId) {
    UUID goalId = UUID.randomUUID();
    db.sql(
            """
            insert into goals.goals
                (id, user_id, title, goal_text, path_text, expected_result, status,
                 planned_end_at, completed_at, version)
            values
                (:id, :userId, 'Reaction goal', 'Goal text', 'Path text', 'Expected result',
                 'completed', now() + interval '30 days', :completedAt, 1)
            """)
        .param("id", goalId)
        .param("userId", authorId)
        .param("completedAt", OffsetDateTime.now(ZoneOffset.UTC))
        .update();
    db.sql(
            """
            insert into goals.reflections (goal_id, result, fact_text, self_score, reflected_at)
            values (:goalId, cast('came_true' as goals.reflection_result),
                    null, cast(8 as smallint), now())
            """)
        .param("goalId", goalId)
        .update();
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

  private void insertReaction(UUID publicationId, UUID userId, String reaction) {
    db.sql(
            """
            insert into feed.reactions (publication_id, user_id, reaction)
            values (:publicationId, :userId, cast(:reaction as feed.reaction_type))
            """)
        .param("publicationId", publicationId)
        .param("userId", userId)
        .param("reaction", reaction)
        .update();
  }

  private int reactionCount(UUID publicationId, UUID userId) {
    return db.sql(
            """
            select count(*) from feed.reactions
            where publication_id = :publicationId and user_id = :userId
            """)
        .param("publicationId", publicationId)
        .param("userId", userId)
        .query(Integer.class)
        .single();
  }

  private String reactionType(UUID publicationId, UUID userId) {
    return db.sql(
            """
            select reaction::text from feed.reactions
            where publication_id = :publicationId and user_id = :userId
            """)
        .param("publicationId", publicationId)
        .param("userId", userId)
        .query(String.class)
        .single();
  }

  private UUID insertReactionUser(UUID publicationId) {
    UUID userId = UUID.randomUUID();
    db.sql(
            """
            insert into identity.users (id, email, password_hash, email_confirmed_at)
            values (:id, :email, 'hash', now())
            """)
        .param("id", userId)
        .param("email", userId + "@example.com")
        .update();
    insertReaction(publicationId, userId, "energy");
    return userId;
  }
}
