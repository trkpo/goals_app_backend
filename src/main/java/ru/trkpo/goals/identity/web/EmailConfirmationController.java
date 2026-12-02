package ru.trkpo.goals.identity.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Size;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.trkpo.goals.common.error.ApiException;
import ru.trkpo.goals.common.error.ErrorCode;
import ru.trkpo.goals.identity.service.EmailConfirmations;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

@RestController
@RequestMapping("/api/v1/identity/email")
class EmailConfirmationController {

  private final EmailConfirmations confirmations;

  EmailConfirmationController(EmailConfirmations confirmations) {
    this.confirmations = confirmations;
  }

  @PostMapping(path = "/confirm", consumes = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<EmailConfirmedResponse> confirm(
      @Valid @RequestBody ConfirmRequest input, BindingResult binding) {
    confirmations.confirm(validEmail(input.email(), binding), input.code());
    return ResponseEntity.ok(new EmailConfirmedResponse(true));
  }

  @PostMapping(path = "/confirm/resend", consumes = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<EmailConfirmationSentResponse> resend(
      @Valid @RequestBody ResendRequest input, BindingResult binding) {
    confirmations.resend(validEmail(input.email(), binding));
    return ResponseEntity.accepted()
        .body(new EmailConfirmationSentResponse(true, EmailConfirmations.CODE_TTL.toSeconds()));
  }

  private static String validEmail(String email, BindingResult binding) {
    if (email == null || email.isBlank() || binding.hasFieldErrors("email")) {
      throw new ApiException(ErrorCode.INVALID_EMAIL, "email");
    }
    return email;
  }

  record ConfirmRequest(@Email @Size(max = 254) String email, String code) {}

  record ResendRequest(@Email @Size(max = 254) String email) {}

  @JsonNaming(SnakeCaseStrategy.class)
  record EmailConfirmedResponse(boolean emailConfirmed) {}

  @JsonNaming(SnakeCaseStrategy.class)
  record EmailConfirmationSentResponse(
      boolean emailConfirmationSent, long emailConfirmationExpiresIn) {}
}
