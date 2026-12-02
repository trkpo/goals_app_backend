package ru.trkpo.goals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "AUTH_JWT_SECRET=" + AuthenticationTests.TEST_SIGNING_SECRET)
@AutoConfigureMockMvc
class EmailConfirmationTests {

  private static final String EMAIL = "/api/v1/identity/email";
  private static final String CONFIRM = EMAIL + "/confirm";
  private static final String RESEND = EMAIL + "/confirm/resend";
  private static final String LOGIN = "/api/v1/identity/auth/login";
  private static final String PASSWORD = "Secret123";
  private static final String INVALID_CODE_MESSAGE = "Код подтверждения некорректный";
  private static final String RESEND_LIMIT_MESSAGE =
      "Новый код можно запросить не чаще одного раза в 5 минут";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient db;
  @Autowired private JsonMapper json;
  @Autowired private PasswordEncoder passwords;

  private UUID userId;
  private String email;

  @BeforeEach
  void createPendingUser() {
    userId = UUID.randomUUID();
    email = userId + "@example.com";
    db.sql(
            """
            insert into identity.users (id, email, password_hash)
            values (:id, :email, :hash)
            """)
        .param("id", userId)
        .param("email", email)
        .param("hash", passwords.encode(PASSWORD))
        .update();
  }

  @Test
  void confirmsEmailAndMakesLoginAvailable() throws Exception {
    insertCode("012345", Instant.now().plus(10, ChronoUnit.MINUTES));

    mvc.perform(confirm("012345"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.email_confirmed").value(true));

    assertThat(isEmailConfirmed()).isTrue();
    assertThat(activeCodes()).isEmpty();

    mvc.perform(
            post(LOGIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", email, "password", PASSWORD))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.email_confirmed").value(true));

    // A confirmation code is single-use.
    mvc.perform(confirm("012345"))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("INVALID_CODE"))
        .andExpect(jsonPath("$.message").value(INVALID_CODE_MESSAGE));
  }

  @Test
  void rejectsWrongCode() throws Exception {
    insertCode("123456", Instant.now().plus(10, ChronoUnit.MINUTES));

    mvc.perform(confirm("654321"))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("INVALID_CODE"))
        .andExpect(jsonPath("$.message").value(INVALID_CODE_MESSAGE))
        .andExpect(jsonPath("$.field").value("code"));

    assertThat(isEmailConfirmed()).isFalse();
    assertThat(activeCodes()).hasSize(1);
  }

  @Test
  void rejectsExpiredCode() throws Exception {
    insertCode(
        "123456",
        Instant.now().minus(1, ChronoUnit.MINUTES),
        Instant.now().minus(11, ChronoUnit.MINUTES));

    mvc.perform(confirm("123456"))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("INVALID_CODE"))
        .andExpect(jsonPath("$.message").value(INVALID_CODE_MESSAGE));

    assertThat(isEmailConfirmed()).isFalse();
  }

  @Test
  void rejectsMalformedCode() throws Exception {
    insertCode("123456", Instant.now().plus(10, ChronoUnit.MINUTES));

    for (String code : new String[] {"12345", "1234567", "12345a"}) {
      mvc.perform(confirm(code))
          .andExpect(status().isUnprocessableContent())
          .andExpect(jsonPath("$.code").value("INVALID_CODE"))
          .andExpect(jsonPath("$.message").value(INVALID_CODE_MESSAGE));
    }

    assertThat(isEmailConfirmed()).isFalse();
  }

  @Test
  void limitsCodeVerificationToThreeAttemptsPerMinute() throws Exception {
    insertCode("123456", Instant.now().plus(10, ChronoUnit.MINUTES));

    for (int attempt = 0; attempt < 3; attempt++) {
      mvc.perform(confirm("654321")).andExpect(status().isUnprocessableContent());
    }

    mvc.perform(confirm("123456"))
        .andExpect(status().isTooManyRequests())
        .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
        .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"));

    db.sql(
            """
            update identity.auth_rate_attempts
            set expires_at = now()
            where bucket = 'verify:EMAIL_CONFIRMATION' and subject = :email
            """)
        .param("email", email)
        .update();

    mvc.perform(confirm("123456"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.email_confirmed").value(true));
  }

  @Test
  void resendInvalidatesPreviousCodeAndStartsFiveMinuteCooldown() throws Exception {
    UUID previousCode = insertCode("123456", Instant.now().plus(10, ChronoUnit.MINUTES));

    mvc.perform(resend())
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.email_confirmation_sent").value(true))
        .andExpect(jsonPath("$.email_confirmation_expires_in").value(600));

    assertThat(activeCodes()).hasSize(1);
    assertThat(isConsumed(previousCode)).isTrue();

    mvc.perform(confirm("123456"))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("INVALID_CODE"));

    mvc.perform(resend())
        .andExpect(status().isTooManyRequests())
        .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
        .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"))
        .andExpect(jsonPath("$.message").value(RESEND_LIMIT_MESSAGE));
  }

  @Test
  void resendIsAvailableAgainAfterCooldown() throws Exception {
    mvc.perform(resend()).andExpect(status().isAccepted());
    assertThat(activeCodes()).hasSize(1);

    db.sql(
            """
            update identity.auth_rate_attempts
            set expires_at = now()
            where bucket = 'send:EMAIL_CONFIRMATION' and subject = :email
            """)
        .param("email", email)
        .update();

    mvc.perform(resend()).andExpect(status().isAccepted());

    assertThat(activeCodes()).hasSize(1);
    assertThat(
            db.sql(
                    """
                    select count(*) from identity.email_confirmation_codes
                    where user_id = :userId
                    """)
                .param("userId", userId)
                .query(Long.class)
                .single())
        .isEqualTo(2L);
  }

  @Test
  void resendResponseDoesNotRevealUnknownAddresses() throws Exception {
    mvc.perform(
            post(RESEND)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    json.writeValueAsString(Map.of("email", UUID.randomUUID() + "@missing.test"))))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.email_confirmation_sent").value(true))
        .andExpect(jsonPath("$.email_confirmation_expires_in").value(600));
  }

  @Test
  void invalidEmailIsRejectedBeforeCodeValidation() throws Exception {
    mvc.perform(
            post(CONFIRM)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    json.writeValueAsString(Map.of("email", "not-an-email", "code", "123456"))))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_EMAIL"))
        .andExpect(jsonPath("$.field").value("email"));

    mvc.perform(
            post(RESEND)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", ""))))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_EMAIL"));
  }

  private MockHttpServletRequestBuilder confirm(String code) throws Exception {
    return post(CONFIRM)
        .contentType(MediaType.APPLICATION_JSON)
        .content(json.writeValueAsString(Map.of("email", email, "code", code)));
  }

  private MockHttpServletRequestBuilder resend() throws Exception {
    return post(RESEND)
        .contentType(MediaType.APPLICATION_JSON)
        .content(json.writeValueAsString(Map.of("email", email)));
  }

  private UUID insertCode(String code, Instant expiresAt) {
    return insertCode(code, expiresAt, Instant.now());
  }

  private UUID insertCode(String code, Instant expiresAt, Instant createdAt) {
    UUID id = UUID.randomUUID();
    db.sql(
            """
            insert into identity.email_confirmation_codes
                (id, user_id, code_hash, expires_at, created_at)
            values (:id, :userId, :hash, :expiresAt, :createdAt)
            """)
        .param("id", id)
        .param("userId", userId)
        .param("hash", passwords.encode(code))
        .param("expiresAt", Timestamp.from(expiresAt))
        .param("createdAt", Timestamp.from(createdAt))
        .update();
    return id;
  }

  private boolean isEmailConfirmed() {
    return db.sql("select email_confirmed_at is not null from identity.users where id = :id")
        .param("id", userId)
        .query(Boolean.class)
        .single();
  }

  private java.util.List<UUID> activeCodes() {
    return db.sql(
            """
            select id from identity.email_confirmation_codes
            where user_id = :userId and consumed_at is null
            """)
        .param("userId", userId)
        .query(UUID.class)
        .list();
  }

  private boolean isConsumed(UUID codeId) {
    return db.sql(
            "select consumed_at is not null from identity.email_confirmation_codes where id = :id")
        .param("id", codeId)
        .query(Boolean.class)
        .single();
  }
}
