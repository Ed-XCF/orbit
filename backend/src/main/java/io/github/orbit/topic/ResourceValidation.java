package io.github.orbit.topic;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.guardrail.Guardrails;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.HashSet;
import java.util.Set;
import org.springframework.http.HttpStatus;

final class ResourceValidation {
  private ResourceValidation() {}

  static void check(TopicCatalog.Configuration config) {
    require(Set.of("finance-v1", "contracts-v1").contains(config.image()));
    var resources = config.resources();
    long bytes = 0;
    var ids = new HashSet<String>();
    for (var skill : resources.skills()) {
      require(ids.add(skill.id()) && !skill.files().getOrDefault("SKILL.md", "").isBlank());
      for (var file : skill.files().entrySet()) {
        String path = file.getKey();
        var parts = path.split("/", -1);
        require(parts.length <= 30 && Normalizer.isNormalized(path, Normalizer.Form.NFC));
        String parent = "";
        for (var part : parts) {
          require(validSegment(part) && !skill.files().containsKey(parent));
          parent = parent.isEmpty() ? part : parent + "/" + part;
        }
        bytes += size(file.getValue());
      }
    }
    var helpers = new HashSet<String>();
    for (var helper : resources.helpers()) {
      require(helpers.add(helper.id()) && validSegment(helper.filename()));
      bytes += size(helper.content());
    }
    var audiences = new HashSet<String>();
    for (var server : resources.servers()) {
      require(
          !server.audience().equals("disabled")
              && audiences.add(server.audience())
              && (server.helper().isEmpty() || helpers.contains(server.helper())));
      require(new HashSet<>(server.tools()).size() == server.tools().size());
      if (!server.endpoint().equals("mock://" + server.audience())) {
        try {
          var endpoint = new URI(server.endpoint());
          require(
              "https".equals(endpoint.getScheme())
                  && endpoint.getHost() != null
                  && endpoint.getUserInfo() == null
                  && endpoint.getQuery() == null
                  && endpoint.getFragment() == null);
        } catch (URISyntaxException error) {
          throw new ServiceException(HttpStatus.UNPROCESSABLE_CONTENT);
        }
      }
    }
    require(bytes <= 8388608);
  }

  private static boolean validSegment(String part) {
    return !part.isBlank()
        && part.equals(part.strip())
        && !part.equals(".")
        && !part.equals("..")
        && part.matches("[\\p{L}\\p{M}\\p{N} ._-]{1,128}");
  }

  private static long size(String text) {
    require(text.indexOf(0) < 0 && !Guardrails.embedsCredential(text));
    return text.getBytes(StandardCharsets.UTF_8).length;
  }

  private static void require(boolean valid) {
    if (!valid) throw new ServiceException(HttpStatus.UNPROCESSABLE_CONTENT);
  }
}
