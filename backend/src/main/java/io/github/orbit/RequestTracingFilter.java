package io.github.orbit;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Slf4j
@Component
@Order(Integer.MIN_VALUE)
public class RequestTracingFilter extends OncePerRequestFilter {
  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String upstream = request.getHeader(Constants.Headers.X_REQUEST_ID);
    String requestId =
        upstream != null && upstream.matches("[a-zA-Z0-9_.:-]{1,128}")
            ? upstream
            : UUID.randomUUID().toString();
    MDC.put("requestId", requestId);
    response.setHeader(Constants.Headers.X_REQUEST_ID, requestId);
    long start = System.nanoTime();
    try {
      chain.doFilter(request, response);
    } finally {
      try {
        long elapsedMillis = (System.nanoTime() - start) / 1_000_000;
        if (response.getStatus() >= 500) {
          log.error(
              "http inbound method={} status={} durationMs={}",
              request.getMethod(),
              response.getStatus(),
              elapsedMillis);
        } else if (response.getStatus() >= 400 || elapsedMillis >= 1000) {
          log.warn(
              "http inbound method={} status={} durationMs={}",
              request.getMethod(),
              response.getStatus(),
              elapsedMillis);
        } else {
          log.info(
              "http inbound method={} status={} durationMs={}",
              request.getMethod(),
              response.getStatus(),
              elapsedMillis);
        }
      } finally {
        MDC.clear();
      }
    }
  }
}
