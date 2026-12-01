package ru.trkpo.goals.audit.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Сервисный токен внутреннего API audit ({@code X-Service-Token}). Пустое значение закрывает
 * маршрут для всех запросов (fail-closed): журнал не должен открываться из-за незаполненного
 * секрета.
 */
@Component
public class AuditServiceToken {

  private final byte[] expected;

  public AuditServiceToken(@Value("${AUDIT_SERVICE_TOKEN:}") String token) {
    this.expected = token.getBytes(StandardCharsets.UTF_8);
  }

  public boolean matches(String presented) {
    if (expected.length == 0 || presented == null) {
      return false;
    }
    return MessageDigest.isEqual(expected, presented.getBytes(StandardCharsets.UTF_8));
  }
}
