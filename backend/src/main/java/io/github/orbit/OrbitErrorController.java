package io.github.orbit;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceError;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

@Slf4j
@RestController
@RequiredArgsConstructor
public class OrbitErrorController implements ErrorController {
  private final ErrorRenderer errorRenderer;
  private final ObjectMapper objectMapper;

  @RequestMapping("${spring.web.error.path:${error.path:/error}}")
  public void error(HttpServletRequest request, HttpServletResponse response) throws IOException {
    if (response.isCommitted()) return;
    Object value = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
    int status = value instanceof Integer code ? code : 500;
    if (status < 400 || status > 599) status = 500;
    Object failure = request.getAttribute(RequestDispatcher.ERROR_EXCEPTION);
    if (failure instanceof Throwable exception) log.error("Unhandled request failure", exception);
    response.setStatus(status);
    if ("HEAD".equals(request.getMethod())) return;
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    response
        .getOutputStream()
        .write(
            objectMapper.writeValueAsBytes(
                new ServiceError(errorRenderer.safeDetail(status, request, response))));
  }
}
