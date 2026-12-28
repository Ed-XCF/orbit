package io.github.orbit.guardrail;

import static org.assertj.core.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class McpDiscoveryTests {
  @Test
  void listsPagesWithoutForwardingCredentials() throws Exception {
    var json = new ObjectMapper();
    var discovery = new McpDiscovery(json, "");
    assertThatThrownBy(
            () ->
                discovery.tools(
                    new McpDiscovery.Target("orders", "https://unregistered.invalid/mcp")))
        .isInstanceOf(io.github.orbit.ServiceExceptionControllerAdvice.ServiceException.class);
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    var calls = new AtomicInteger();
    server.createContext(
        "/mcp",
        exchange -> {
          try (exchange) {
            var msg = json.readTree(exchange.getRequestBody());
            var header = exchange.getRequestHeaders();
            assertThat(header.getFirst("Authorization")).isNull();
            int n = calls.incrementAndGet();
            if (n == 1) {
              assertThat(msg.path("method").asString()).isEqualTo("initialize");
              exchange.getResponseHeaders().add("Mcp-Session-Id", "fixture");
            } else {
              assertThat(header.getFirst("Mcp-Session-Id")).isEqualTo("fixture");
              if (n == 2) {
                assertThat(msg.path("method").asString()).isEqualTo("notifications/initialized");
                exchange.sendResponseHeaders(202, -1);
                return;
              }
              assertThat(msg.path("method").asString()).isEqualTo("tools/list");
              if (n == 4)
                assertThat(msg.path("params").path("cursor").asString()).isEqualTo("page2");
            }
            String result =
                switch (n) {
                  case 1 -> "{\"protocolVersion\":\"2025-06-18\"}";
                  case 3 -> "{\"tools\":[{\"name\":\"read\"}],\"nextCursor\":\"page2\"}";
                  default -> "{\"tools\":[{\"name\":\"list\"}]}";
                };
            var body =
                ("{\"jsonrpc\":\"2.0\",\"id\":"
                        + msg.path("id").asInt()
                        + ",\"result\":"
                        + result
                        + "}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
          }
        });
    server.start();
    try {
      assertThat(
              discovery.fetch(
                  java.net.URI.create(
                      "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp")))
          .containsExactly("read", "list");
    } finally {
      server.stop(0);
    }
  }
}
