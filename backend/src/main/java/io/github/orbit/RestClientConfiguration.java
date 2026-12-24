package io.github.orbit;

import java.io.IOException;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;
import org.slf4j.MDC;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

@Slf4j
@Configuration
public class RestClientConfiguration {
  @Bean(destroyMethod = "close")
  public CloseableHttpClient outboundHttpClient() {
    var manager =
        PoolingHttpClientConnectionManagerBuilder.create()
            .setMaxConnTotal(200)
            .setMaxConnPerRoute(200)
            .setDefaultConnectionConfig(
                ConnectionConfig.custom().setConnectTimeout(Timeout.ofSeconds(5)).build())
            .build();
    return HttpClients.custom()
        .setConnectionManager(manager)
        .disableAutomaticRetries()
        .setDefaultRequestConfig(
            RequestConfig.custom()
                .setConnectionRequestTimeout(Timeout.ofSeconds(5))
                .setResponseTimeout(Timeout.ofSeconds(30))
                .build())
        .build();
  }

  @Bean
  public RestClient restClientSnake(RestClient.Builder builder, CloseableHttpClient client) {
    return builder
        .requestFactory(new HttpComponentsClientHttpRequestFactory(client))
        .requestInterceptor(this::trace)
        .build();
  }

  private ClientHttpResponse trace(
      HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {
    String requestId = MDC.get("requestId");
    request
        .getHeaders()
        .set(
            Constants.Headers.X_REQUEST_ID,
            StringUtils.hasText(requestId) ? requestId : UUID.randomUUID().toString());
    var response = execution.execute(request, body);
    log.info(
        "http outbound method={} host={} status={}",
        request.getMethod(),
        request.getURI().getHost(),
        response.getStatusCode());
    return response;
  }
}
