package ru.trkpo.goals;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

/** Незаданный AUDIT_SERVICE_TOKEN закрывает маршрут для всех, включая верный на вид токен. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "AUDIT_SERVICE_TOKEN=")
@AutoConfigureMockMvc
class AuditReadApiFailClosedTests {

  @Autowired private MockMvc mvc;

  @Test
  void unsetTokenRejectsEveryRequest() throws Exception {
    mvc.perform(get("/api/v1/audit/events"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    mvc.perform(get("/api/v1/audit/events").header("X-Service-Token", "any-token"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    mvc.perform(get("/api/v1/audit/events").header("X-Service-Token", ""))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
  }
}
