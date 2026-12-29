package io.github.orbit.guardrail;

import io.github.orbit.SandboxPath;
import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.TopicResources;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.HashSet;
import org.springframework.http.HttpStatus;

public final class ResourceValidation {
  private ResourceValidation() {}

  public static void check(TopicResources resources) {
    var git = resources.git();
    if (git != null) {
      require(resources.templates().isEmpty());
      require(
          validEndpoint(git.url())
              && git.url().matches("https://[a-zA-Z0-9.-]+(:[0-9]{1,5})?(/[a-zA-Z0-9._~-]+)+/?"));
      var uri = URI.create(git.url());
      require(uri.getPort() != 0 && uri.getPort() <= 65535 && uri.normalize().equals(uri));
      String branch = git.branch();
      require(!branch.startsWith("-") && !branch.endsWith(".") && !branch.contains(".."));
      for (var part : branch.split("/", -1))
        require(
            part.matches("[\\p{L}\\p{N}_.+-]+")
                && !part.startsWith(".")
                && !part.endsWith(".lock"));
    }
    var ids = new HashSet<String>();
    for (var skill : resources.skills()) {
      require(ids.add(skill.id()) && !skill.files().getOrDefault("SKILL.md", "").isBlank());
      for (var file : skill.files().entrySet()) {
        String path = file.getKey();
        var parts = path.split("/", -1);
        require(parts.length <= 30 && Normalizer.isNormalized(path, Normalizer.Form.NFC));
        String parent = "";
        for (var part : parts) {
          require(SandboxPath.validSegment(part) && !skill.files().containsKey(parent));
          parent = parent.isEmpty() ? part : parent + "/" + part;
        }
        checkText(file.getValue());
      }
    }
    for (var file : resources.templates().entrySet()) {
      String path = file.getKey();
      require(SandboxPath.valid("worktree/templates/" + path));
      for (int slash = path.indexOf('/'); slash >= 0; slash = path.indexOf('/', slash + 1))
        require(!resources.templates().containsKey(path.substring(0, slash)));
      try {
        byte[] raw = java.util.Base64.getDecoder().decode(file.getValue());
        require(java.util.Base64.getEncoder().encodeToString(raw).equals(file.getValue()));
        require(!Guardrails.embedsCredential(new String(raw, StandardCharsets.UTF_8)));
      } catch (IllegalArgumentException invalid) {
        throw new ServiceException(HttpStatus.UNPROCESSABLE_CONTENT);
      }
    }
    var helpers = new HashSet<String>();
    for (var helper : resources.helpers()) {
      require(helpers.add(helper.id()) && SandboxPath.validSegment(helper.filename()));
      checkText(helper.content());
    }
    var audiences = new HashSet<String>();
    for (var server : resources.servers()) {
      require(
          !server.audience().equals("disabled")
              && audiences.add(server.audience())
              && helpers.contains(server.helper()));
      require(new HashSet<>(server.tools()).size() == server.tools().size());
      require(validEndpoint(server.endpoint()));
    }
  }

  static boolean validEndpoint(String value) {
    try {
      var endpoint = new URI(value);
      return ("https".equals(endpoint.getScheme())
              || ("http".equals(endpoint.getScheme()) && "127.0.0.1".equals(endpoint.getHost())))
          && endpoint.getHost() != null
          && endpoint.getUserInfo() == null
          && endpoint.getQuery() == null
          && endpoint.getFragment() == null;
    } catch (URISyntaxException error) {
      return false;
    }
  }

  private static void checkText(String text) {
    require(text.indexOf(0) < 0 && !Guardrails.embedsCredential(text));
  }

  private static void require(boolean valid) {
    if (!valid) throw new ServiceException(HttpStatus.UNPROCESSABLE_CONTENT);
  }
}
