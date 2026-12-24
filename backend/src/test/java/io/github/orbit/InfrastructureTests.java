package io.github.orbit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

class InfrastructureTests {
  @Test
  void auditClockTruncatesAndRejectsNonCanonicalTimestamps() {
    var raw = Instant.parse("2026-12-24T01:02:03.123456789Z");
    var canonical = Instant.parse("2026-12-24T01:02:03.123456Z");
    assertThat(MicroInstant.of(raw).value()).isEqualTo(canonical);
    assertThatThrownBy(() -> MicroInstant.ofCanonical(raw))
        .isInstanceOf(IllegalArgumentException.class);
    var provider =
        new ClockConfiguration().microsecondDateTimeProvider(Clock.fixed(raw, ZoneOffset.UTC));
    assertThat(provider.getNow()).contains(canonical);
  }

  @Test
  void asyncExecutorPropagatesAndClearsRequestContext() throws Exception {
    var executor = new AsyncConfiguration().applicationTaskExecutor();
    executor.initialize();
    try {
      MDC.put("requestId", "request-one");
      var inherited = new CompletableFuture<String>();
      executor.execute(() -> inherited.complete(MDC.get("requestId")));
      assertThat(inherited.get(5, TimeUnit.SECONDS)).isEqualTo("request-one");
      MDC.clear();
      var clean = new CompletableFuture<Map<String, String>>();
      executor.execute(() -> clean.complete(MDC.getCopyOfContextMap()));
      assertThat(clean.get(5, TimeUnit.SECONDS)).isNullOrEmpty();
    } finally {
      MDC.clear();
      executor.shutdown();
    }
  }

  @Test
  void invalidBodyReturnsSafeDetailAndTraceHeader() throws Exception {
    var mvc =
        MockMvcBuilders.standaloneSetup(new ProbeController())
            .setControllerAdvice(new ServiceExceptionControllerAdvice(new ErrorRenderer()))
            .addFilters(new RequestTracingFilter())
            .build();
    mvc.perform(
            post("/probe")
                .contentType(MediaType.APPLICATION_JSON)
                .header("Accept-Language", "en")
                .header(Constants.Headers.X_REQUEST_ID, "request-one")
                .content("{broken secret"))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.detail").value("Invalid request body"))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                .string(Constants.Headers.X_REQUEST_ID, "request-one"));
    assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
  }

  @Test
  void errorsUseWeightedLanguageAndSafeFallback() {
    var renderer = new ErrorRenderer();
    var request = new org.springframework.mock.web.MockHttpServletRequest();
    var response = new org.springframework.mock.web.MockHttpServletResponse();
    request.addHeader("Accept-Language", "en;q=0, zh-CN;q=0.8, id;q=0.2");
    assertThat(renderer.safeDetail(500, request, response)).isEqualTo("服务内部错误");
    assertThat(response.getHeader("Content-Language")).isEqualTo("zh");
    var empty = new org.springframework.mock.web.MockHttpServletRequest();
    assertThat(renderer.safeDetail(404, empty, response)).isEqualTo("Sumber daya tidak ditemukan");
  }

  @Test
  void openApiSchemaUsesSnakeCase() {
    var configuration = new SpringDocConfiguration();
    var converters = new io.swagger.v3.core.converter.ModelConverters();
    converters.addConverter(configuration.modelResolver(configuration.objectMapperSwagger()));
    var schemas = converters.read(SchemaProbe.class);
    assertThat(schemas.get("SchemaProbe").getProperties())
        .containsKey("user_name")
        .doesNotContainKey("userName");
  }

  public record SchemaProbe(String userName) {}

  @RestController
  static class ProbeController {
    @PostMapping("/probe")
    Input probe(@Valid @RequestBody Input input) {
      return input;
    }
  }

  record Input(@NotBlank String userName) {}
}
