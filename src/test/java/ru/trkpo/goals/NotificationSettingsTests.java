package ru.trkpo.goals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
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
import ru.trkpo.goals.goals.domain.GoalCreate;
import ru.trkpo.goals.goals.service.GoalsService;
import ru.trkpo.goals.identity.service.AccessTokens;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class NotificationSettingsTests {

  private static final String SETTINGS = "/api/v1/notifications/settings";
  private static final String ACTIVITY = "/api/v1/notifications/activity";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient db;
  @Autowired private AccessTokens tokens;
  @Autowired private GoalsService goals;

  private UUID userId;
  private UUID otherId;
  private String token;
  private String otherToken;

  @BeforeEach
  void setUp() {
    db.sql("delete from notifications.reminders").update();
    db.sql("delete from notifications.settings").update();
    userId = insertUser();
    otherId = insertUser();
    token = tokens.issue(userId).value();
    otherToken = tokens.issue(otherId).value();
  }

  @Test
  void settingsHaveDefaults() throws Exception {
    mvc.perform(get(SETTINGS).header(HttpHeaders.AUTHORIZATION, auth(token)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.email_duplicate_enabled").value(false))
        .andExpect(jsonPath("$.default_remind_after_days").value(1));
  }

  @Test
  void settingsCanBeUpdatedPartially() throws Exception {
    mvc.perform(
            patch(SETTINGS)
                .header(HttpHeaders.AUTHORIZATION, auth(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email_duplicate_enabled\":true}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.email_duplicate_enabled").value(true))
        .andExpect(jsonPath("$.default_remind_after_days").value(1));

    mvc.perform(
            patch(SETTINGS)
                .header(HttpHeaders.AUTHORIZATION, auth(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"default_remind_after_days\":7}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.email_duplicate_enabled").value(true))
        .andExpect(jsonPath("$.default_remind_after_days").value(7));

    mvc.perform(
            patch(SETTINGS)
                .header(HttpHeaders.AUTHORIZATION, auth(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"default_remind_after_days\":0}"))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("INVALID_REMIND_AFTER_DAYS"))
        .andExpect(jsonPath("$.field").value("default_remind_after_days"));

    mvc.perform(
            patch(SETTINGS)
                .header(HttpHeaders.AUTHORIZATION, auth(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("REQUIRED_FIELD"));
  }

  @Test
  void settingsPatchWithSameKeyReplaysResponse() throws Exception {
    String body = "{\"email_duplicate_enabled\":true,\"default_remind_after_days\":4}";

    mvc.perform(
            patch(SETTINGS)
                .header(HttpHeaders.AUTHORIZATION, auth(token))
                .header("Idempotency-Key", "settings-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andExpect(status().isOk());
    mvc.perform(
            patch(SETTINGS)
                .header(HttpHeaders.AUTHORIZATION, auth(token))
                .header("Idempotency-Key", "settings-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.email_duplicate_enabled").value(true))
        .andExpect(jsonPath("$.default_remind_after_days").value(4));
  }

  @Test
  void activityUsesCustomDaysAndCreatesReminder() throws Exception {
    UUID goalId = insertGoal(userId);

    mvc.perform(activityRequest(token, goalId, true, 3))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.goal_id").value(goalId.toString()))
        .andExpect(jsonPath("$.enabled").value(true))
        .andExpect(jsonPath("$.remind_after_days").value(3));

    assertThat(reminderEnabled(goalId)).isTrue();
    assertThat(reminderDays(goalId)).isEqualTo(3);
    assertThat(reminderScheduledAt(goalId)).isNotNull();
    assertThat(scheduledOffsetSeconds(goalId)).isEqualTo(3 * 24 * 60 * 60L);
  }

  @Test
  void activityUsesDefaultDaysWhenOmitted() throws Exception {
    mvc.perform(
            patch(SETTINGS)
                .header(HttpHeaders.AUTHORIZATION, auth(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"default_remind_after_days\":5}"))
        .andExpect(status().isOk());
    UUID goalId = insertGoal(userId);

    mvc.perform(activityRequest(token, goalId, true, null))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.remind_after_days").value(5));
    assertThat(reminderDays(goalId)).isEqualTo(5);
    assertThat(scheduledOffsetSeconds(goalId)).isEqualTo(5 * 24 * 60 * 60L);
  }

  @Test
  void creatingGoalCreatesEnabledReminderWithScheduleFromCreationDate() {
    var created =
        goals.create(
            userId,
            new GoalCreate(
                "Default reminder goal",
                "Goal text",
                "Path text",
                "Expected result",
                Instant.now().plus(30, ChronoUnit.DAYS),
                true));

    assertThat(reminderEnabled(created.id())).isTrue();
    assertThat(reminderCount(created.id())).isEqualTo(1);
    assertThat(scheduledOffsetSeconds(created.id())).isEqualTo(24 * 60 * 60L);
  }

  @Test
  void draftReminderIsScheduledOnActivation() {
    var created =
        goals.create(
            userId,
            new GoalCreate(
                "Draft reminder goal",
                "Goal text",
                "Path text",
                "Expected result",
                Instant.now().plus(30, ChronoUnit.DAYS),
                false));

    assertThat(reminderEnabled(created.id())).isTrue();
    assertThat(reminderScheduledAt(created.id())).isNull();

    goals.updateStatus(created.id(), userId, "active", null);

    assertThat(reminderScheduledAt(created.id())).isNotNull();

    var createdAt =
        db.sql("select created_at from goals.goals where id = :goalId")
            .param("goalId", created.id())
            .query(OffsetDateTime.class)
            .single();
    var scheduledAt = reminderScheduledAt(created.id());
    assertThat(scheduledAt.toInstant()).isEqualTo(createdAt.toInstant().plus(1, ChronoUnit.DAYS));
  }

  @Test
  void disabledDraftReminderStaysDisabledOnActivation() throws Exception {
    var created =
        goals.create(
            userId,
            new GoalCreate(
                "Disabled reminder goal",
                "Goal text",
                "Path text",
                "Expected result",
                Instant.now().plus(30, ChronoUnit.DAYS),
                false));

    mvc.perform(activityRequest(token, created.id(), false, null)).andExpect(status().isOk());
    goals.updateStatus(created.id(), userId, "active", null);

    assertThat(reminderEnabled(created.id())).isFalse();
    assertThat(reminderScheduledAt(created.id())).isNull();
  }

  @Test
  void disablingActivityClearsSchedule() throws Exception {
    UUID goalId = insertGoal(userId);
    mvc.perform(activityRequest(token, goalId, true, 3)).andExpect(status().isOk());

    mvc.perform(activityRequest(token, goalId, false, null))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.enabled").value(false));

    assertThat(reminderEnabled(goalId)).isFalse();
    assertThat(reminderScheduledAt(goalId)).isNull();
  }

  @Test
  void activityIsOwnerOnlyAndRequiresGoal() throws Exception {
    UUID goalId = insertGoal(otherId);

    mvc.perform(activityRequest(token, goalId, true, 3))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("FORBIDDEN"));

    mvc.perform(
            put(ACTIVITY)
                .header(HttpHeaders.AUTHORIZATION, auth(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":true}"))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("GOAL_ID_REQUIRED"));

    mvc.perform(
            put(ACTIVITY)
                .header(HttpHeaders.AUTHORIZATION, auth(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"goal_id\":\"" + UUID.randomUUID() + "\",\"enabled\":true}"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
  }

  @Test
  void activityWithSameKeyReplaysAndDoesNotDuplicate() throws Exception {
    UUID goalId = insertGoal(userId);

    mvc.perform(activityRequest(token, goalId, true, 3).header("Idempotency-Key", "activity-1"))
        .andExpect(status().isOk());
    mvc.perform(activityRequest(token, goalId, true, 3).header("Idempotency-Key", "activity-1"))
        .andExpect(status().isOk());

    assertThat(reminderCount(goalId)).isEqualTo(1);
  }

  private MockHttpServletRequestBuilder activityRequest(
      String accessToken, UUID goalId, boolean enabled, Integer remindAfterDays) {
    String body =
        "{\"goal_id\":\""
            + goalId
            + "\",\"enabled\":"
            + enabled
            + (remindAfterDays == null ? "" : ",\"remind_after_days\":" + remindAfterDays)
            + "}";
    return put(ACTIVITY)
        .header(HttpHeaders.AUTHORIZATION, auth(accessToken))
        .contentType(MediaType.APPLICATION_JSON)
        .content(body);
  }

  private String auth(String accessToken) {
    return "Bearer " + accessToken;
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

  private UUID insertGoal(UUID ownerId) {
    UUID id = UUID.randomUUID();
    db.sql(
            """
            insert into goals.goals
                (id, user_id, title, goal_text, path_text, expected_result, status,
                 planned_end_at, version)
            values
                (:id, :userId, 'Reminder goal', 'Goal text', 'Path text', 'Expected result',
                 'active', now() + interval '30 days', 1)
            """)
        .param("id", id)
        .param("userId", ownerId)
        .update();
    return id;
  }

  private boolean reminderEnabled(UUID goalId) {
    return db.sql("select enabled from notifications.reminders where goal_id = :goalId")
        .param("goalId", goalId)
        .query(Boolean.class)
        .single();
  }

  private int reminderDays(UUID goalId) {
    return db.sql("select remind_after_days from notifications.reminders where goal_id = :goalId")
        .param("goalId", goalId)
        .query(Integer.class)
        .single();
  }

  private OffsetDateTime reminderScheduledAt(UUID goalId) {
    return db.sql("select scheduled_at from notifications.reminders where goal_id = :goalId")
        .param("goalId", goalId)
        .query(OffsetDateTime.class)
        .optional()
        .orElse(null);
  }

  private long scheduledOffsetSeconds(UUID goalId) {
    return db.sql(
            """
            select cast(extract(epoch from (scheduled_at - created_at)) as bigint)
            from notifications.reminders
            where goal_id = :goalId
            """)
        .param("goalId", goalId)
        .query(Long.class)
        .single();
  }

  private int reminderCount(UUID goalId) {
    return db.sql("select count(*) from notifications.reminders where goal_id = :goalId")
        .param("goalId", goalId)
        .query(Integer.class)
        .single();
  }
}
