package io.github.orbit.topic;

import io.github.orbit.TopicResources;
import io.github.orbit.sandbox.SnapshotStore;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** Compare only callable tools and their authentication bindings, never labels or unused files. */
final class McpGrants {
  private McpGrants() {}

  private record Binding(String endpoint, String helper, String filename, String content) {}

  static String describe(TopicResources resources, SnapshotStore objects) {
    var helpers =
        resources.helpers().stream().collect(Collectors.toMap(TopicResources.Helper::id, h -> h));
    var grants = new ArrayList<String>();
    for (var server : resources.servers()) {
      var helper = helpers.get(server.helper());
      String binding =
          objects.fingerprint(
              new Binding(server.endpoint(), server.helper(), helper.filename(), helper.content()));
      // Both identifiers are validated, neither can contain ':' or ','.
      for (var tool : server.tools()) grants.add(server.audience() + ":" + binding + ":" + tool);
    }
    return String.join(",", grants);
  }

  private static List<String> entries(String audience, String grants) {
    if (audience.isEmpty()) return List.of();
    return grants == null ? List.of() : List.of(grants.split(","));
  }

  static boolean permits(String audience, String grants, String target, String tool) {
    return audience != null
        && target != null
        && tool != null
        && entries(audience, grants).stream()
            .anyMatch(
                grant ->
                    !grant.startsWith(target + "::")
                        && grant.startsWith(target + ":")
                        && grant.endsWith(":" + tool));
  }

  static boolean retained(TopicAccess.Resources pinned, TopicAccess.Policy current) {
    var allowed = new HashSet<>(entries(current.audience(), current.mcpGrants()));
    var targets = Set.copyOf(List.of(pinned.audience().split(",")));
    if (!pinned.audience().isEmpty() && pinned.mcpGrants() == null) return false;
    for (var entry : entries(pinned.audience(), pinned.mcpGrants())) {
      if (entry.contains("::")) return false;
      if (targets.contains(entry.substring(0, entry.indexOf(':'))) && !allowed.contains(entry))
        return false;
    }
    return true;
  }
}
