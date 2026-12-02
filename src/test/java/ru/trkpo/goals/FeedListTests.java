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
class FeedListTests {

  private static final String FEED = "/api/v1/feed";
  private static final OffsetDateTime BASE_TIME =
      OffsetDateTime.of(2026, 11, 1, 12, 0, 0, 0, ZoneOffset.UTC);

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient db;
  @Autowired private AccessTokens tokens;
  @Autowired private JsonMapper json;

  private UUID viewerId;
  private String token;

  @BeforeEach
  void setUp() {
    db.sql("delete from feed.reactions").update();
    db.sql("delete from feed.projection_deletions").update();
    db.sql("delete from feed.publications").update();
    insertAvatar("avatar_01");
    viewerId = insertUser(BASE_TIME, null);
    token = tokens.issue(viewerId).value();
  }

  @Test
  void anonymousFeedContainsOnlyVisiblePublicationsOfActiveAuthors() throws Exception {
    UUID author = insertUser(BASE_TIME, null);
    UUID hiddenAuthor = insertUser(BASE_TIME, null);
    UUID deletedAuthor = insertUser(BASE_TIME, BASE_TIME);
    UUID visible = insertPublication(author, "came_true", null, 7, BASE_TIME);
    insertPublication(hiddenAuthor, "came_true", null, 6, BASE_TIME.plusHours(1), "hidden");
    insertPublication(deletedAuthor, "came_true", null, 5, BASE_TIME.plusHours(2));

    mvc.perform(get(FEED).param("sort", "newest"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(1))
        .andExpect(jsonPath("$.items[0].publication_id").value(visible.toString()))
        .andExpect(jsonPath("$.items[0].author.user_id").value(author.toString()))
        .andExpect(jsonPath("$.items[0].author.nickname").value("nick"))
        .andExpect(jsonPath("$.items[0].author.avatar_id").value("avatar_01"))
        .andExpect(jsonPath("$.items[0].title").value("Feed goal"))
        .andExpect(jsonPath("$.items[0].text").value(nullValue()))
        .andExpect(jsonPath("$.items[0].expected_result").value("Expected result"))
        .andExpect(jsonPath("$.items[0].result").value("came_true"))
        .andExpect(jsonPath("$.items[0].self_score").value(7))
        .andExpect(jsonPath("$.items[0].reactions.support").value(0))
        .andExpect(jsonPath("$.items[0].reactions.energy").value(0))
        .andExpect(jsonPath("$.items[0].reactions_total").value(0))
        .andExpect(jsonPath("$.items[0].my_reaction").value(nullValue()));
  }

  @Test
  void popularSortUsesReactionTotalsAndReturnsCounts() throws Exception {
    UUID firstAuthor = insertUser(BASE_TIME, null);
    UUID secondAuthor = insertUser(BASE_TIME, null);
    UUID first = insertPublication(firstAuthor, "partially", "Partly", 8, BASE_TIME);
    insertPublication(secondAuthor, "partially", "Partly", 6, BASE_TIME.plusHours(1));
    insertReaction(first, viewerId, "support");
    insertReaction(first, insertUser(BASE_TIME, null), "support");
    insertReaction(first, insertUser(BASE_TIME, null), "energy");

    mvc.perform(get(FEED).param("sort", "popular"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].publication_id").value(first.toString()))
        .andExpect(jsonPath("$.items[0].reactions.support").value(2))
        .andExpect(jsonPath("$.items[0].reactions.energy").value(1))
        .andExpect(jsonPath("$.items[0].reactions_total").value(3))
        .andExpect(jsonPath("$.items[0].my_reaction").value(nullValue()));
  }

  @Test
  void authenticatedReaderGetsOwnReaction() throws Exception {
    UUID author = insertUser(BASE_TIME, null);
    UUID publication = insertPublication(author, "partially", "Fact", 9, BASE_TIME);
    insertReaction(publication, viewerId, "energy");

    mvc.perform(
            get(FEED).param("sort", "newest").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].my_reaction").value("energy"));
  }

  @Test
  void resultFilterIsAppliedToThePage() throws Exception {
    UUID author = insertUser(BASE_TIME, null);
    insertPublication(author, "came_true", null, 7, BASE_TIME);
    insertPublication(author, "failed", "It did not happen", 4, BASE_TIME.plusHours(1));

    mvc.perform(get(FEED).param("sort", "newest").param("result", "failed"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(1))
        .andExpect(jsonPath("$.items[0].result").value("failed"))
        .andExpect(jsonPath("$.items[0].text").value("It did not happen"));
  }

  @Test
  void resultFilterAppliesBeforePagination() throws Exception {
    UUID author = insertUser(BASE_TIME, null);
    UUID newestFailed =
        insertPublication(author, "failed", "First failure", 4, BASE_TIME.plusHours(3));
    insertPublication(author, "came_true", null, 7, BASE_TIME.plusHours(2));
    UUID olderFailed =
        insertPublication(author, "failed", "Second failure", 5, BASE_TIME.plusHours(1));

    MvcResult first =
        mvc.perform(get(FEED).param("sort", "newest").param("result", "failed").param("limit", "1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].publication_id").value(newestFailed.toString()))
            .andExpect(jsonPath("$.items[0].result").value("failed"))
            .andReturn();
    String cursor =
        json.readTree(first.getResponse().getContentAsString()).get("next_cursor").asString();

    mvc.perform(
            get(FEED)
                .param("sort", "newest")
                .param("result", "failed")
                .param("limit", "1")
                .param("cursor", cursor))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(1))
        .andExpect(jsonPath("$.items[0].publication_id").value(olderFailed.toString()))
        .andExpect(jsonPath("$.items[0].result").value("failed"));
  }

  @Test
  void cursorPaginatesWithoutDuplicates() throws Exception {
    UUID author = insertUser(BASE_TIME, null);
    insertPublication(author, "came_true", null, 7, BASE_TIME);
    UUID second = insertPublication(author, "came_true", null, 6, BASE_TIME.plusHours(1));
    insertPublication(author, "came_true", null, 5, BASE_TIME.plusHours(2));

    MvcResult first =
        mvc.perform(get(FEED).param("sort", "newest").param("limit", "1"))
            .andExpect(status().isOk())
            .andReturn();
    String cursor =
        json.readTree(first.getResponse().getContentAsString()).get("next_cursor").asString();

    mvc.perform(get(FEED).param("sort", "newest").param("limit", "1").param("cursor", cursor))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(1))
        .andExpect(jsonPath("$.items[0].publication_id").value(second.toString()));
  }

  @Test
  void popularCursorContinuesAfterTheLastReactionCount() throws Exception {
    UUID author = insertUser(BASE_TIME, null);
    UUID mostPopular = insertPublication(author, "came_true", null, 9, BASE_TIME);
    UUID secondPopular = insertPublication(author, "came_true", null, 8, BASE_TIME.plusHours(1));
    insertPublication(author, "came_true", null, 7, BASE_TIME.plusHours(2));
    insertReaction(mostPopular, viewerId, "support");
    insertReaction(mostPopular, insertUser(BASE_TIME, null), "support");
    insertReaction(mostPopular, insertUser(BASE_TIME, null), "energy");
    insertReaction(secondPopular, viewerId, "support");
    insertReaction(secondPopular, insertUser(BASE_TIME, null), "support");

    MvcResult first =
        mvc.perform(get(FEED).param("sort", "popular").param("limit", "1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].publication_id").value(mostPopular.toString()))
            .andReturn();
    String cursor =
        json.readTree(first.getResponse().getContentAsString()).get("next_cursor").asString();

    mvc.perform(get(FEED).param("sort", "popular").param("limit", "1").param("cursor", cursor))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].publication_id").value(secondPopular.toString()));
  }

  @Test
  void invalidQueryParametersReturnContractErrors() throws Exception {
    mvc.perform(get(FEED).param("sort", "unknown"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_SORT"))
        .andExpect(jsonPath("$.field").value("sort"));

    mvc.perform(get(FEED).param("result", "unknown"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_RESULT"))
        .andExpect(jsonPath("$.field").value("result"));

    mvc.perform(get(FEED).param("limit", "0"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
        .andExpect(jsonPath("$.field").value("limit"));

    mvc.perform(get(FEED).param("cursor", "not-a-cursor"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
  }

  private UUID insertUser(OffsetDateTime createdAt, OffsetDateTime deletedAt) {
    UUID id = UUID.randomUUID();
    db.sql(
            """
            insert into identity.users
                (id, email, password_hash, email_confirmed_at, created_at, deleted_at)
            values (:id, :email, 'hash', now(), :createdAt, :deletedAt)
            """)
        .param("id", id)
        .param("email", id + "@example.com")
        .param("createdAt", createdAt)
        .param("deletedAt", deletedAt)
        .update();
    db.sql(
            """
            insert into profiles.profiles (user_id, nickname, avatar_id)
            values (:id, 'nick', 'avatar_01')
            """)
        .param("id", id)
        .update();
    return id;
  }

  private UUID insertPublication(
      UUID authorId, String result, String factText, int score, OffsetDateTime publishedAt) {
    return insertPublication(authorId, result, factText, score, publishedAt, "visible");
  }

  private UUID insertPublication(
      UUID authorId,
      String result,
      String factText,
      int score,
      OffsetDateTime publishedAt,
      String visibility) {
    UUID goalId = UUID.randomUUID();
    db.sql(
            """
            insert into goals.goals
                (id, user_id, title, goal_text, path_text, expected_result, status,
                 planned_end_at, completed_at, version)
            values
                (:id, :userId, 'Feed goal', 'Goal text', 'Path text', 'Expected result',
                 'completed', now() + interval '30 days', :completedAt, 1)
            """)
        .param("id", goalId)
        .param("userId", authorId)
        .param("completedAt", publishedAt)
        .update();
    db.sql(
            """
            insert into goals.reflections (goal_id, result, fact_text, self_score, reflected_at)
            values (:goalId, cast(:result as goals.reflection_result), :factText,
                    cast(:score as smallint), :reflectedAt)
            """)
        .param("goalId", goalId)
        .param("result", result)
        .param("factText", factText)
        .param("score", score)
        .param("reflectedAt", publishedAt)
        .update();
    return db.sql(
            """
            insert into feed.publications
                (goal_id, author_id, visibility, published_at)
            values (:goalId, :authorId, cast(:visibility as feed.publication_visibility),
                    :publishedAt)
            returning id
            """)
        .param("goalId", goalId)
        .param("authorId", authorId)
        .param("visibility", visibility)
        .param("publishedAt", publishedAt)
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

  private void insertAvatar(String avatarId) {
    db.sql(
            """
            insert into profiles.avatars (avatar_id, url, content_type, image_data)
            values (:id, :url, 'image/png', '\\x'::bytea)
            on conflict (avatar_id) do nothing
            """)
        .param("id", avatarId)
        .param("url", "/api/v1/profiles/avatars/" + avatarId)
        .update();
  }
}
