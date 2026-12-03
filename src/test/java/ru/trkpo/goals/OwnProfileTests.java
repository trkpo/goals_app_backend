package ru.trkpo.goals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import ru.trkpo.goals.identity.mail.VerificationMail;
import ru.trkpo.goals.identity.service.AccessTokens;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class OwnProfileTests {

  private static final String ME = "/api/v1/profiles/me";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient db;
  @Autowired private AccessTokens tokens;
  @MockitoBean private VerificationMail mail;

  private UUID userId;
  private String email;
  private String auth;

  @BeforeEach
  void setUp() {
    userId = UUID.randomUUID();
    email = userId + "@example.com";
    db.sql(
            """
            insert into identity.users (id, email, password_hash, email_confirmed_at)
            values (:id, :email, 'test-hash', now())
            """)
        .param("id", userId)
        .param("email", email)
        .update();
    db.sql("insert into profiles.profiles (user_id, nickname) values (:id, 'initial')")
        .param("id", userId)
        .update();
    auth = "Bearer " + tokens.issue(userId).value();
  }

  @Test
  void readsOwnerOnlyAndCalculatesStatsFromExistingGoals() throws Exception {
    mvc.perform(get(ME)).andExpect(status().isUnauthorized());
    mvc.perform(get(ME).header(HttpHeaders.AUTHORIZATION, auth))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
        .andExpect(jsonPath("$.email").value(email))
        .andExpect(jsonPath("$.stats.average_self_score").value(0.0));

    UUID published = addCompletedGoal(7);
    addCompletedGoal(8);
    db.sql("insert into feed.publications (goal_id, author_id) values (:goal, :user)")
        .param("goal", published)
        .param("user", userId)
        .update();
    mvc.perform(get(ME).header(HttpHeaders.AUTHORIZATION, auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.stats.goals_created").value(2))
        .andExpect(jsonPath("$.stats.results_published").value(1))
        .andExpect(jsonPath("$.stats.average_self_score").value(7.5));
  }

  @Test
  void validatesUpdatesAndChecksVersionAtomically() throws Exception {
    mvc.perform(
            patch(ME)
                .header(HttpHeaders.AUTHORIZATION, auth)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nickname\":\"updated\"}"))
        .andExpect(status().is(428));
    mvc.perform(update("\"0\"", "{\"nickname\":\"x\"}"))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("NICKNAME_INVALID"));
    mvc.perform(update("\"0\"", "{\"avatar_id\":\"missing\"}"))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("AVATAR_INVALID"));
    mvc.perform(update("\"0\"", "{\"nickname\":\"Новый ник\"}"))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
        .andExpect(jsonPath("$.nickname").value("Новый ник"));
    mvc.perform(update("\"0\"", "{\"nickname\":\"stale\"}"))
        .andExpect(status().isConflict())
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
        .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
  }

  @Test
  void changesEmailOnlyAfterOneSuccessfulConfirmation() throws Exception {
    String target = "new-" + email;
    when(mail.sendConfirmation(eq(target), anyString())).thenReturn(true);
    mvc.perform(
            update("\"0\"", "{\"email\":\"" + target + "\"}")
                .header("Idempotency-Key", "email-change"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.email").value(email));
    mvc.perform(
            update("\"0\"", "{\"email\":\"" + target + "\"}")
                .header("Idempotency-Key", "email-change"))
        .andExpect(status().isOk());
    mvc.perform(update("\"0\"", "{\"email\":\"" + target + "\"}"))
        .andExpect(status().isTooManyRequests())
        .andExpect(header().exists(HttpHeaders.RETRY_AFTER));

    var code = ArgumentCaptor.forClass(String.class);
    verify(mail).sendConfirmation(eq(target), code.capture());
    assertThat(code.getValue()).matches("[0-9]{6}");
    mvc.perform(confirm("invalid")).andExpect(status().isUnprocessableContent());
    mvc.perform(confirm(code.getValue()))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
        .andExpect(jsonPath("$.email").value(target));
    mvc.perform(confirm(code.getValue())).andExpect(status().isUnprocessableContent());
  }

  @Test
  void failedMailRollsBackProfileAndPendingAddress() throws Exception {
    String target = "failed-" + email;
    mvc.perform(update("\"0\"", "{\"nickname\":\"changed\",\"email\":\"" + target + "\"}"))
        .andExpect(status().isServiceUnavailable());
    mvc.perform(get(ME).header(HttpHeaders.AUTHORIZATION, auth))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
        .andExpect(jsonPath("$.nickname").value("initial"))
        .andExpect(jsonPath("$.email").value(email));
    assertThat(
            db.sql("select count(*) from identity.profile_email_changes where user_id = :id")
                .param("id", userId)
                .query(Integer.class)
                .single())
        .isZero();
  }

  private UUID addCompletedGoal(int score) {
    UUID goal =
        db.sql(
                """
                insert into goals.goals (user_id, title, goal_text, path_text, expected_result,
                                         status, planned_end_at, completed_at)
                values (:user, 'Title', 'Goal', 'Path', 'Result', 'completed', now(), now())
                returning id
                """)
            .param("user", userId)
            .query(UUID.class)
            .single();
    db.sql(
            """
            insert into goals.reflections (goal_id, result, self_score)
            values (:id, 'came_true', :score)
            """)
        .param("id", goal)
        .param("score", score)
        .update();
    return goal;
  }

  private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder update(
      String version, String body) {
    return patch(ME)
        .header(HttpHeaders.AUTHORIZATION, auth)
        .header(HttpHeaders.IF_MATCH, version)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body);
  }

  private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder confirm(
      String code) {
    return post(ME + "/email/confirm")
        .header(HttpHeaders.AUTHORIZATION, auth)
        .contentType(MediaType.APPLICATION_JSON)
        .content("{\"code\":\"" + code + "\"}");
  }
}
