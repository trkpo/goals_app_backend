package ru.trkpo.goals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import ru.trkpo.goals.identity.service.AccessTokens;
import tools.jackson.databind.json.JsonMapper;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "AUDIT_SERVICE_TOKEN=" + AuditReadApiTests.SERVICE_TOKEN)
@AutoConfigureMockMvc
class AuditReadApiTests {

  static final String SERVICE_TOKEN = "test-audit-service-token";
  private static final String EVENTS = "/api/v1/audit/events";
  private static final Instant BASE = Instant.parse("2026-11-01T10:00:00Z");

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient db;
  @Autowired private JsonMapper json;
  @Autowired private AccessTokens tokens;

  private UUID userId;
  private UUID otherUserId;

  @BeforeEach
  void setUp() {
    userId = UUID.randomUUID();
    otherUserId = UUID.randomUUID();
    insertUser(userId);
    insertUser(otherUserId);
  }

  @Test
  void missingServiceTokenIsUnauthorized() throws Exception {
    insertEvent(UUID.randomUUID(), "goal", UUID.randomUUID(), "create", userId, BASE, "{}");
    mvc.perform(get(EVENTS))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
  }

  @Test
  void wrongServiceTokenIsUnauthorized() throws Exception {
    mvc.perform(get(EVENTS).header("X-Service-Token", "wrong-token"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
  }

  @Test
  void userBearerTokenDoesNotGrantAuditAccess() throws Exception {
    mvc.perform(get(EVENTS).header("Authorization", "Bearer " + tokens.issue(userId).value()))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
  }

  @Test
  void correctTokenReturnsEvents() throws Exception {
    UUID entityId = UUID.randomUUID();
    UUID eventId =
        insertEvent(
            UUID.randomUUID(), "goal", entityId, "create", userId, BASE, "{\"title\":\"Бег\"}");
    mvc.perform(
            get(EVENTS)
                .header("X-Service-Token", SERVICE_TOKEN)
                .param("user_id", userId.toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(1))
        .andExpect(jsonPath("$.items[0].event_id").value(eventId.toString()))
        .andExpect(jsonPath("$.items[0].entity_type").value("goal"))
        .andExpect(jsonPath("$.items[0].entity_id").value(entityId.toString()))
        .andExpect(jsonPath("$.items[0].operation").value("create"))
        .andExpect(jsonPath("$.items[0].user_id").value(userId.toString()))
        .andExpect(jsonPath("$.items[0].occurred_at").isString())
        .andExpect(jsonPath("$.items[0].occurred_at").value(containsString("2026-11-01T10:00:00")))
        .andExpect(jsonPath("$.items[0].payload.title").value("Бег"))
        .andExpect(jsonPath("$.next_cursor").value(nullValue()));
  }

  @Test
  void emptyJournalReturnsEmptyPage() throws Exception {
    mvc.perform(
            get(EVENTS)
                .header("X-Service-Token", SERVICE_TOKEN)
                .param("user_id", userId.toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(0))
        .andExpect(jsonPath("$.next_cursor").value(nullValue()));
  }

  @Test
  void filtersByUserAndEntityType() throws Exception {
    insertEvent(UUID.randomUUID(), "goal", UUID.randomUUID(), "create", userId, BASE, "{}");
    insertEvent(UUID.randomUUID(), "post", UUID.randomUUID(), "create", userId, BASE, "{}");
    insertEvent(UUID.randomUUID(), "goal", UUID.randomUUID(), "create", otherUserId, BASE, "{}");

    mvc.perform(
            get(EVENTS)
                .header("X-Service-Token", SERVICE_TOKEN)
                .param("user_id", userId.toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(2));

    mvc.perform(
            get(EVENTS)
                .header("X-Service-Token", SERVICE_TOKEN)
                .param("user_id", userId.toString())
                .param("entity_type", "post"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(1))
        .andExpect(jsonPath("$.items[0].entity_type").value("post"));
  }

  @Test
  void fromAndToBoundariesAreInclusive() throws Exception {
    Instant earlier = BASE.minusSeconds(3600);
    Instant later = BASE.plusSeconds(3600);
    insertEvent(UUID.randomUUID(), "goal", UUID.randomUUID(), "create", userId, earlier, "{}");
    UUID middle =
        insertEvent(UUID.randomUUID(), "goal", UUID.randomUUID(), "update", userId, BASE, "{}");
    insertEvent(UUID.randomUUID(), "goal", UUID.randomUUID(), "delete", userId, later, "{}");

    mvc.perform(
            get(EVENTS)
                .header("X-Service-Token", SERVICE_TOKEN)
                .param("user_id", userId.toString())
                .param("from", BASE.toString())
                .param("to", BASE.toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(1))
        .andExpect(jsonPath("$.items[0].event_id").value(middle.toString()));
  }

  @Test
  void paginationIsStableWithEqualTimestamps() throws Exception {
    List<UUID> ids = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      ids.add(
          insertEvent(UUID.randomUUID(), "goal", UUID.randomUUID(), "create", userId, BASE, "{}"));
    }

    var seen = new HashSet<String>();
    String cursor = null;
    int pages = 0;
    do {
      var request =
          get(EVENTS)
              .header("X-Service-Token", SERVICE_TOKEN)
              .param("user_id", userId.toString())
              .param("limit", "2");
      if (cursor != null) {
        request = request.param("cursor", cursor);
      }
      MvcResult result = mvc.perform(request).andExpect(status().isOk()).andReturn();
      var body = json.readTree(result.getResponse().getContentAsString());
      var items = body.get("items");
      assertThat(items.size()).isLessThanOrEqualTo(2);
      for (var item : items) {
        assertThat(seen.add(item.get("event_id").asString())).isTrue();
      }
      var next = body.get("next_cursor");
      cursor = next == null || next.isNull() ? null : next.asString();
      pages++;
    } while (cursor != null && pages < 10);

    assertThat(pages).isEqualTo(3);
    assertThat(seen).hasSize(5);
    assertThat(seen).containsExactlyInAnyOrderElementsOf(ids.stream().map(UUID::toString).toList());
  }

  @Test
  void invalidCursorIsRejected() throws Exception {
    mvc.perform(
            get(EVENTS).header("X-Service-Token", SERVICE_TOKEN).param("cursor", "not-a-cursor"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
  }

  @Test
  void invalidEntityTypeIsRejected() throws Exception {
    mvc.perform(get(EVENTS).header("X-Service-Token", SERVICE_TOKEN).param("entity_type", "user"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
        .andExpect(jsonPath("$.field").value("entity_type"));
  }

  @Test
  void invalidUserIdIsRejected() throws Exception {
    mvc.perform(get(EVENTS).header("X-Service-Token", SERVICE_TOKEN).param("user_id", "not-uuid"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
        .andExpect(jsonPath("$.field").value("user_id"));
  }

  @Test
  void invalidTimestampIsRejected() throws Exception {
    mvc.perform(get(EVENTS).header("X-Service-Token", SERVICE_TOKEN).param("from", "yesterday"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
        .andExpect(jsonPath("$.field").value("from"));
  }

  @Test
  void limitOutOfRangeIsRejected() throws Exception {
    mvc.perform(get(EVENTS).header("X-Service-Token", SERVICE_TOKEN).param("limit", "0"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.field").value("limit"));
    mvc.perform(get(EVENTS).header("X-Service-Token", SERVICE_TOKEN).param("limit", "101"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.field").value("limit"));
  }

  private void insertUser(UUID id) {
    db.sql(
            """
            insert into identity.users (id, email, password_hash, email_confirmed_at)
            values (:id, :email, '$2b$10$5HLiXh17mUeQIOJOpqppvu3MLOIBZa6DdWGvZ3WXULgWPHn7kNOf.', now())
            """)
        .param("id", id)
        .param("email", id + "@example.com")
        .update();
  }

  private UUID insertEvent(
      UUID id,
      String entityType,
      UUID entityId,
      String operation,
      UUID user,
      Instant occurredAt,
      String payload) {
    db.sql(
            """
            insert into audit.events (id, entity_type, entity_id, operation, user_id, occurred_at, payload)
            values (:id, cast(:entityType as audit.entity_type), :entityId,
                    cast(:operation as audit.operation_type), :userId, :occurredAt, cast(:payload as jsonb))
            """)
        .param("id", id)
        .param("entityType", entityType)
        .param("entityId", entityId)
        .param("operation", operation)
        .param("userId", user)
        .param("occurredAt", OffsetDateTime.ofInstant(occurredAt, ZoneOffset.UTC))
        .param("payload", payload)
        .update();
    return id;
  }
}
