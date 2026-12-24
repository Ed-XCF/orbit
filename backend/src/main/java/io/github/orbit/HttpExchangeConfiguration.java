package io.github.orbit;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

@Configuration
@Profile("local")
class HttpExchangeConfiguration {
  @Bean
  AgentExchange agentExchange(
      RestClient restClientSnake,
      @Value("${orbit.agent-url}") String url,
      @Value("${orbit.agent-token}") String token) {
    return client(restClientSnake, url, token, AgentExchange.class);
  }

  @Bean
  PlatformExchange platformExchange(
      RestClient restClientSnake,
      @Value("${orbit.platform-url}") String url,
      @Value("${orbit.platform-token}") String token) {
    return client(restClientSnake, url, token, PlatformExchange.class);
  }

  private <T> T client(RestClient restClientSnake, String url, String token, Class<T> type) {
    if (!url.matches("http://127[.]0[.]0[.]1:[0-9]{1,5}"))
      throw new IllegalArgumentException("Expected loopback agent");
    var client =
        restClientSnake
            .mutate()
            .baseUrl(url)
            .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token)
            .build();
    return HttpServiceProxyFactory.builderFor(RestClientAdapter.create(client))
        .build()
        .createClient(type);
  }
}
