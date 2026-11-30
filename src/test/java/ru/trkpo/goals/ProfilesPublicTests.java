package ru.trkpo.goals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import ru.trkpo.goals.identity.service.AccessTokens;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class ProfilesPublicTests {

  private static final String PROFILES = "/api/v1/profiles";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient db;
  @Autowired private AccessTokens tokens;

  private UUID userId;
  private String userEmail;
  private String token;
  private OffsetDateTime registeredAt;

  @BeforeEach
  void setUp() {
    db.sql("delete from profiles.profiles").update();
    db.sql("delete from profiles.avatars").update();

    userId = UUID.randomUUID();
    userEmail = userId + "@example.com";
    registeredAt = OffsetDateTime.of(2026, 10, 7, 12, 0, 0, 0, ZoneOffset.UTC);
    insertUser(userId, userEmail, registeredAt, null);
    insertAvatar("avatar_03");
    insertProfile(userId, "nick", "avatar_03", 12, 5);
    token = tokens.issue(userId).value();
  }

  @Test
  void returnsPublicProfileWithoutEmail() throws Exception {
    var result =
        mvc.perform(get(PROFILES + "/{userId}", userId).header(HttpHeaders.AUTHORIZATION, auth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.user_id").value(userId.toString()))
            .andExpect(jsonPath("$.nickname").value("nick"))
            .andExpect(jsonPath("$.avatar_id").value("avatar_03"))
            .andExpect(jsonPath("$.registered_at").value("2026-10-07T12:00:00Z"))
            .andExpect(jsonPath("$.stats.goals_created").value(12))
            .andExpect(jsonPath("$.stats.results_published").value(5))
            .andExpect(jsonPath("$.email").doesNotExist())
            .andReturn();

    assertThat(result.getResponse().getContentAsString()).doesNotContain(userEmail);
  }

  @Test
  void returnsAnotherUsersPublicProfileWithoutEmail() throws Exception {
    UUID otherUserId = UUID.randomUUID();
    String otherEmail = otherUserId + "@example.com";
    insertUser(otherUserId, otherEmail, registeredAt, null);
    insertProfile(otherUserId, "other-nick", "avatar_03", 4, 2);

    var result =
        mvc.perform(
                get(PROFILES + "/{userId}", otherUserId).header(HttpHeaders.AUTHORIZATION, auth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.user_id").value(otherUserId.toString()))
            .andExpect(jsonPath("$.nickname").value("other-nick"))
            .andExpect(jsonPath("$.avatar_id").value("avatar_03"))
            .andExpect(jsonPath("$.registered_at").value("2026-10-07T12:00:00Z"))
            .andExpect(jsonPath("$.stats.goals_created").value(4))
            .andExpect(jsonPath("$.stats.results_published").value(2))
            .andExpect(jsonPath("$.email").doesNotExist())
            .andReturn();

    assertThat(result.getResponse().getContentAsString())
        .doesNotContain(userEmail)
        .doesNotContain(otherEmail);
  }

  @Test
  void profileWithoutAvatarReturnsNullAvatar() throws Exception {
    UUID withoutAvatar = UUID.randomUUID();
    insertUser(withoutAvatar, withoutAvatar + "@example.com", registeredAt, null);
    insertProfile(withoutAvatar, "noavatar", null, 0, 0);

    mvc.perform(
            get(PROFILES + "/{userId}", withoutAvatar).header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.avatar_id").value(nullValue()))
        .andExpect(jsonPath("$.stats.goals_created").value(0))
        .andExpect(jsonPath("$.stats.results_published").value(0));
  }

  @Test
  void unknownUserReturnsProfileNotFound() throws Exception {
    mvc.perform(
            get(PROFILES + "/{userId}", UUID.randomUUID())
                .header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("PROFILE_NOT_FOUND"));
  }

  @Test
  void existingUserWithoutProfileReturnsProfileNotFound() throws Exception {
    UUID withoutProfile = UUID.randomUUID();
    insertUser(withoutProfile, withoutProfile + "@example.com", registeredAt, null);

    mvc.perform(
            get(PROFILES + "/{userId}", withoutProfile).header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("PROFILE_NOT_FOUND"));
  }

  @Test
  void deletedUserReturnsProfileNotFound() throws Exception {
    UUID deletedUserId = UUID.randomUUID();
    insertUser(
        deletedUserId,
        deletedUserId + "@example.com",
        registeredAt,
        OffsetDateTime.now(ZoneOffset.UTC));
    insertProfile(deletedUserId, "deleted", null, 3, 1);

    mvc.perform(
            get(PROFILES + "/{userId}", deletedUserId).header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("PROFILE_NOT_FOUND"));
  }

  @Test
  void profileRequiresAuthentication() throws Exception {
    mvc.perform(get(PROFILES + "/{userId}", userId))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"))
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
  }

  @Test
  void avatarsRouteIsNotCapturedByProfileRoute() throws Exception {
    mvc.perform(get(PROFILES + "/avatars").header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].avatar_id").value("avatar_03"));
  }

  private String auth() {
    return "Bearer " + token;
  }

  private void insertUser(
      UUID id, String email, OffsetDateTime createdAt, OffsetDateTime deletedAt) {
    db.sql(
            """
            insert into identity.users (id, email, password_hash, email_confirmed_at,
                                        created_at, deleted_at)
            values (:id, :email, 'hash', now(), :createdAt, :deletedAt)
            """)
        .param("id", id)
        .param("email", email)
        .param("createdAt", createdAt)
        .param("deletedAt", deletedAt)
        .update();
  }

  private void insertAvatar(String id) {
    db.sql(
            """
            insert into profiles.avatars (avatar_id, url, content_type, image_data)
            values (:id, :url, 'image/png', '\\x'::bytea)
            """)
        .param("id", id)
        .param("url", PROFILES + "/avatars/" + id)
        .update();
  }

  private void insertProfile(
      UUID profileUserId,
      String nickname,
      String avatarId,
      int goalsCreated,
      int resultsPublished) {
    db.sql(
            """
            insert into profiles.profiles
                (user_id, nickname, avatar_id, goals_created, results_published)
            values (:userId, :nickname, :avatarId, :goalsCreated, :resultsPublished)
            """)
        .param("userId", profileUserId)
        .param("nickname", nickname)
        .param("avatarId", avatarId)
        .param("goalsCreated", goalsCreated)
        .param("resultsPublished", resultsPublished)
        .update();
  }
}
