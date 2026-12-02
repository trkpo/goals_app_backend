package ru.trkpo.goals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import ru.trkpo.goals.identity.mail.VerificationMail;
import ru.trkpo.goals.identity.service.AuthRateLimits;
import ru.trkpo.goals.identity.service.AuthRateLimits.CodePurpose;
import tools.jackson.databind.json.JsonMapper;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "AUTH_JWT_SECRET=" + AuthenticationTests.TEST_SIGNING_SECRET)
@AutoConfigureMockMvc
class RegistrationTests {

  private static final String REGISTER = "/api/v1/identity/auth/register";
  private static final String PASSWORD = "Secret123";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient db;
  @Autowired private JsonMapper json;
  @Autowired private PasswordEncoder passwords;
  @Autowired private AuthRateLimits rateLimits;
  @MockitoBean private VerificationMail mail;

  @Test
  void createsPendingAccountAndStoresTheHashOfTheMailedCode() throws Exception {
    String email = newEmail();
    when(mail.sendConfirmation(eq(email), anyString())).thenReturn(true);
    var response =
        mvc.perform(register(email.toUpperCase(Locale.ROOT), PASSWORD))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.email").value(email))
            .andExpect(jsonPath("$.created_at").isString())
            .andExpect(jsonPath("$.email_confirmation_sent").value(true))
            .andExpect(jsonPath("$.email_confirmation_expires_in").value(600))
            .andReturn();
    UUID userId =
        UUID.fromString(
            json.readTree(response.getResponse().getContentAsByteArray())
                .get("user_id")
                .asString());

    var code = ArgumentCaptor.forClass(String.class);
    verify(mail).sendConfirmation(eq(email), code.capture());
    assertThat(code.getValue()).matches("[0-9]{6}");

    var row =
        db.sql(
                """
                select u.password_hash, u.email_confirmed_at, c.code_hash, c.consumed_at,
                       extract(epoch from (c.expires_at - c.created_at))::integer as ttl
                from identity.users u join identity.email_confirmation_codes c on c.user_id = u.id
                where u.id = :id
                """)
            .param("id", userId)
            .query()
            .singleRow();
    assertThat(row.get("email_confirmed_at")).isNull();
    assertThat(row.get("consumed_at")).isNull();
    assertThat(row.get("ttl")).isEqualTo(600);
    assertThat(passwords.matches(PASSWORD, (String) row.get("password_hash"))).isTrue();
    assertThat(passwords.matches(code.getValue(), (String) row.get("code_hash"))).isTrue();

    mvc.perform(
            post("/api/v1/identity/email/confirm")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("email", email, "code", code.getValue()))))
        .andExpect(status().isOk());
    var login =
        mvc.perform(
                post("/api/v1/identity/auth/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsBytes(Map.of("email", email, "password", PASSWORD))))
            .andExpect(status().isOk())
            .andReturn();
    String token =
        json.readTree(login.getResponse().getContentAsByteArray()).get("access_token").asString();

    mvc.perform(get("/api/v1/profiles/{userId}", userId).header("Authorization", "Bearer " + token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.nickname").value("Пользователь"));
  }

  @Test
  void replaysRegistrationWithoutResendingAndRejectsDuplicateEmail() throws Exception {
    String email = newEmail();
    var first =
        mvc.perform(register(email, PASSWORD).header("Idempotency-Key", "registration-test"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.email_confirmation_sent").value(false))
            .andReturn();
    var replay =
        mvc.perform(register(email, PASSWORD).header("Idempotency-Key", "registration-test"))
            .andExpect(status().isCreated())
            .andReturn();
    assertThat(replay.getResponse().getContentAsByteArray())
        .isEqualTo(first.getResponse().getContentAsByteArray());
    mvc.perform(register(email, "Different123").header("Idempotency-Key", "registration-test"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));
    mvc.perform(register(email.toUpperCase(Locale.ROOT), PASSWORD))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("EMAIL_TAKEN"));
    verify(mail).sendConfirmation(eq(email), anyString());
  }

  @Test
  void registrationStartsCooldownForResendingConfirmationCode() throws Exception {
    String email = newEmail();
    mvc.perform(register(email, PASSWORD)).andExpect(status().isCreated());

    mvc.perform(
            post("/api/v1/identity/email/confirm/resend")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("email", email))))
        .andExpect(status().isTooManyRequests())
        .andExpect(header().exists("Retry-After"))
        .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"));
    verify(mail).sendConfirmation(eq(email), anyString());
  }

  @Test
  void rejectsInvalidInputBeforeSendingMail() throws Exception {
    mvc.perform(register("Test <user@example.com>", PASSWORD))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_EMAIL"));
    mvc.perform(register(newEmail(), "password123"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("WEAK_PASSWORD"));
    verifyNoInteractions(mail);
  }

  @Test
  void codeCooldownRejectsRegistrationAndRollsBackTheAccount() throws Exception {
    String email = newEmail();
    rateLimits.recordCodeRequest(CodePurpose.EMAIL_CONFIRMATION, email);
    mvc.perform(register(email, PASSWORD))
        .andExpect(status().isTooManyRequests())
        .andExpect(header().exists("Retry-After"))
        .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"));
    assertThat(
            db.sql("select count(*) from identity.users where email = :email")
                .param("email", email)
                .query(Integer.class)
                .single())
        .isZero();
    verifyNoInteractions(mail);
  }

  private MockHttpServletRequestBuilder register(String email, String password) {
    return post(REGISTER)
        .contentType(MediaType.APPLICATION_JSON)
        .content(json.writeValueAsBytes(Map.of("email", email, "password", password)));
  }

  private static String newEmail() {
    return UUID.randomUUID() + "@example.com";
  }
}
