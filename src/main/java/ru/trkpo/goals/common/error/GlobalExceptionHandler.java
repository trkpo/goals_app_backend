package ru.trkpo.goals.common.error;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import ru.trkpo.goals.common.web.RequestId;

/**
 * Единственное место, где исключения превращаются в ответ. Клиент получает только {@link
 * ErrorResponse}: сообщение исключения, трассировка и детали БД в ответ не попадают, они остаются в
 * журнале рядом с {@code request_id}.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

  @ExceptionHandler(ApiException.class)
  ResponseEntity<Object> handleApi(ApiException ex, HttpServletRequest request) {
    ErrorCode code = ex.code();
    if (code.status().is5xxServerError()) {
      log.error("Ошибка {} при обработке запроса", code, ex);
    } else {
      log.debug("Ошибка {}: {}", code, ex.getMessage());
    }
    var response = body(code, ex.getMessage(), ex.field(), request);
    if (ex instanceof RateLimitException limited) {
      return ResponseEntity.status(code.status())
          .headers(response.getHeaders())
          .header(HttpHeaders.RETRY_AFTER, Long.toString(limited.retryAfterSeconds()))
          .body(response.getBody());
    }
    return response;
  }

  /** Всё непредвиденное: клиенту общий текст, причина только в журнале. */
  @ExceptionHandler(Exception.class)
  ResponseEntity<Object> handleUnexpected(Exception ex, HttpServletRequest request) {
    log.error("Необработанная ошибка", ex);
    ErrorCode code = ErrorCode.INTERNAL_ERROR;
    return body(code, code.defaultMessage(), null, request);
  }

  /** Ошибки проверки {@code @Valid}: 422, поле — первое с ошибкой. */
  @Override
  protected ResponseEntity<Object> handleMethodArgumentNotValid(
      MethodArgumentNotValidException ex,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    FieldError error = ex.getBindingResult().getFieldErrors().stream().findFirst().orElse(null);
    if (error == null) {
      return body(ErrorCode.REQUIRED_FIELD, null, null, request);
    }
    return body(
        codeOf(error.getDefaultMessage(), ErrorCode.REQUIRED_FIELD),
        null,
        toJsonPath(error.getField()),
        request);
  }

  @Override
  protected ResponseEntity<Object> handleHandlerMethodValidationException(
      HandlerMethodValidationException ex,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    if (!ex.isForReturnValue()) {
      for (var result : ex.getParameterValidationResults()) {
        String field = requestParameterName(result.getMethodParameter());
        if (field != null && !result.getResolvableErrors().isEmpty()) {
          var error = result.getResolvableErrors().getFirst();
          ErrorCode code = codeOf(error.getDefaultMessage(), ErrorCode.INVALID_REQUEST);
          return body(code, null, field, request);
        }
      }
    }
    return handleExceptionInternal(ex, null, headers, status, request);
  }

  @Nullable
  private static String requestParameterName(MethodParameter parameter) {
    RequestParam query = parameter.getParameterAnnotation(RequestParam.class);
    PathVariable path = parameter.getParameterAnnotation(PathVariable.class);
    if (query != null) {
      return declaredName(query.name(), query.value(), parameter);
    }
    if (path != null) {
      return declaredName(path.name(), path.value(), parameter);
    }
    return null;
  }

  @Nullable
  private static String declaredName(String name, String value, MethodParameter parameter) {
    if (!name.isEmpty()) {
      return name;
    }
    return value.isEmpty() ? parameter.getParameterName() : value;
  }

  /**
   * Стандартные ошибки Spring MVC (неизвестный маршрут, метод, формат, битое тело) тоже идут в
   * единый конверт; сообщение берём из кода, а не из исключения.
   */
  @Override
  protected ResponseEntity<Object> handleExceptionInternal(
      Exception ex,
      @Nullable Object body,
      HttpHeaders headers,
      HttpStatusCode statusCode,
      WebRequest request) {
    ErrorCode code = ErrorCode.forStatus(statusCode.value());
    if (statusCode.is5xxServerError()) {
      log.error("Ошибка {} при обработке запроса", code, ex);
    }
    return ResponseEntity.status(statusCode)
        .headers(headers)
        .contentType(MediaType.APPLICATION_JSON)
        .body(errorResponse(code, null, null, request));
  }

  /**
   * Ограничение валидации называет код ошибки в {@code message}: {@code @Size(message =
   * "TITLE_LENGTH")}. Для остальных сообщений используем общий код выбранного типа валидации.
   */
  private static ErrorCode codeOf(@Nullable String message, ErrorCode fallback) {
    return Arrays.stream(ErrorCode.values())
        .filter(c -> c.name().equals(message))
        .filter(c -> c.status().value() == 400 || c.status().value() == 422)
        .findFirst()
        .orElse(fallback);
  }

  /** {@code reflection.factText} → {@code reflection.fact_text}, как в JSON. */
  private static String toJsonPath(String property) {
    return property
        .replaceAll("([A-Z])([A-Z][a-z])", "$1_$2")
        .replaceAll("([a-z0-9])([A-Z])", "$1_$2")
        .toLowerCase(Locale.ROOT);
  }

  private static ResponseEntity<Object> body(
      ErrorCode code, @Nullable String message, @Nullable String field, Object request) {
    return ResponseEntity.status(code.status())
        .contentType(MediaType.APPLICATION_JSON)
        .body(errorResponse(code, message, field, request));
  }

  private static ErrorResponse errorResponse(
      ErrorCode code, @Nullable String message, @Nullable String field, Object request) {
    return new ErrorResponse(
        code.name(),
        message != null ? message : code.defaultMessage(),
        field,
        requestIdOf(request));
  }

  @Nullable
  private static String requestIdOf(Object request) {
    if (request instanceof HttpServletRequest http) {
      return RequestId.of(http);
    }
    if (request instanceof ServletWebRequest web) {
      return RequestId.of(web.getRequest());
    }
    return null;
  }
}
