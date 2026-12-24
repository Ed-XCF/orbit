package io.github.orbit;

import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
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
      @Value("${orbit.agent-token}") String token,
      @Value("${orbit.identity-token}") String identity,
      @Value("${orbit.service-token}") String service) {
    if (!url.matches("http://127[.]0[.]0[.]1:[0-9]{1,5}")
        || Set.of(token, identity, service).stream().anyMatch(t -> t.isBlank() || t.length() < 32))
      throw new IllegalArgumentException("Invalid mock configuration");
    var client =
        restClientSnake
            .mutate()
            .baseUrl(url)
            .defaultHeader(org.springframework.http.HttpHeaders.AUTHORIZATION, "Bearer " + token)
            .build();
    return HttpServiceProxyFactory.builderFor(RestClientAdapter.create(client))
        .build()
        .createClient(AgentExchange.class);
  }
}
