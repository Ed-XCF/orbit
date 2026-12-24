package io.github.orbit;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.ConstraintViolationException;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;

@RestControllerAdvice
@RequiredArgsConstructor
public class ServiceExceptionControllerAdvice {
  private final ErrorRenderer errorRenderer;

  @ExceptionHandler(ServiceException.class)
  public ResponseEntity<ServiceError> service(
      ServiceException exception, HttpServletRequest request, HttpServletResponse response) {
    return ResponseEntity.status(exception.getStatus())
        .body(
            new ServiceError(
                errorRenderer.safeDetail(exception.getStatus().value(), request, response)));
  }

  @ExceptionHandler({
    HttpMessageNotReadableException.class,
    MethodArgumentNotValidException.class,
    MissingRequestHeaderException.class,
    HandlerMethodValidationException.class,
    ConstraintViolationException.class
  })
  public ResponseEntity<ServiceError> invalidRequest(
      Exception exception, HttpServletRequest request, HttpServletResponse response) {
    return ResponseEntity.status(HttpStatus.UNPROCESSABLE_CONTENT)
        .body(new ServiceError(errorRenderer.safeDetail(422, request, response)));
  }

  @Getter
  public static class ServiceException extends RuntimeException {
    private final HttpStatus status;

    public ServiceException(HttpStatus status) {
      super(status.getReasonPhrase());
      this.status = status;
    }
  }

  public record ServiceError(String detail) {}
}
