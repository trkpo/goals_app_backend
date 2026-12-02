package ru.trkpo.goals.identity.web;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ru.trkpo.goals.common.error.ApiException;
import ru.trkpo.goals.common.error.ErrorCode;
import ru.trkpo.goals.common.idempotency.Idempotency;
import ru.trkpo.goals.identity.service.Registration;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;
import tools.jackson.databind.json.JsonMapper;

@RestController
class RegistrationController {

  private static final String PATH = "/api/v1/identity/auth/register";
  private static final Pattern PASSWORD = Pattern.compile("(?=.*[0-9])(?=.*[A-Z])[!-~]{8,32}");

  private final Registration registration;
  private final Idempotency idempotency;
  private final JsonMapper json;

  RegistrationController(Registration registration, Idempotency idempotency, JsonMapper json) {
    this.registration = registration;
    this.idempotency = idempotency;
    this.json = json;
  }

  @PostMapping(path = PATH, consumes = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<byte[]> register(@RequestBody byte[] body, HttpServletRequest request) {
    JsonNode input = readInput(body);
    String email = validatedEmail(input.path("email").asString(""));
    String password = input.path("password").asString("");
    if (!input.path("password").isString() || !PASSWORD.matcher(password).matches()) {
      throw new ApiException(ErrorCode.WEAK_PASSWORD, "password");
    }

    return idempotency.execute(
        "registration:" + email,
        request.getMethod(),
        PATH,
        request.getHeader("Idempotency-Key"),
        body,
        () -> {
          var result = registration.register(email, password);
          var identity = result.identity();
          var response =
              new RegisterResponse(
                  identity.id(),
                  identity.email(),
                  identity.createdAt(),
                  result.confirmationSent(),
                  result.expiresIn());
          return ResponseEntity.status(HttpStatus.CREATED)
              .contentType(MediaType.APPLICATION_JSON)
              .body(json.writeValueAsBytes(response));
        });
  }

  private JsonNode readInput(byte[] body) {
    try {
      JsonNode input = json.readTree(body);
      if (input.isObject()) {
        return input;
      }
    } catch (JacksonException exception) {
      throw new ApiException(ErrorCode.INVALID_REQUEST);
    }
    throw new ApiException(ErrorCode.INVALID_REQUEST);
  }

  private static String validatedEmail(String email) {
    try {
      if (email.length() <= 254 && email.indexOf('\r') < 0 && email.indexOf('\n') < 0) {
        var address = new InternetAddress(email, true);
        address.validate();
        if (email.equals(address.getAddress()) && !address.isGroup()) {
          return email.toLowerCase(Locale.ROOT);
        }
      }
    } catch (AddressException exception) {
      throw new ApiException(ErrorCode.INVALID_EMAIL, "email");
    }
    throw new ApiException(ErrorCode.INVALID_EMAIL, "email");
  }

  @JsonNaming(SnakeCaseStrategy.class)
  record RegisterResponse(
      UUID userId,
      String email,
      Instant createdAt,
      boolean emailConfirmationSent,
      long emailConfirmationExpiresIn) {}
}
