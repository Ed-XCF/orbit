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
      boolean builtin = helper == null && server.endpoint().equals("mock://" + server.audience());
      String binding =
          builtin
              ? ""
              : objects.fingerprint(
                  new Binding(
                      server.endpoint(),
                      server.helper(),
                      helper == null ? "" : helper.filename(),
                      helper == null ? "" : helper.content()));
      // Both identifiers are validated, neither can contain ':' or ','.
      for (var tool : server.tools()) grants.add(server.audience() + ":" + binding + ":" + tool);
    }
    return String.join(",", grants);
  }

  private static List<String> entries(String audience, String grants) {
    if (audience.isEmpty()) return List.of();
    // Pre-console releases used the builtin helper and one query tool.
    return grants == null ? List.of(audience + "::query") : List.of(grants.split(","));
  }

  static boolean permits(String audience, String grants, String target, String tool) {
    return audience != null
        && target != null
        && tool != null
        && entries(audience, grants).stream()
            .anyMatch(grant -> grant.startsWith(target + ":") && grant.endsWith(":" + tool));
  }

  static boolean retained(TopicAccess.Resources pinned, TopicAccess.Policy current) {
    var allowed = new HashSet<>(entries(current.audience(), current.mcpGrants()));
    var targets = Set.copyOf(List.of(pinned.audience().split(",")));
    for (var entry : entries(pinned.audience(), pinned.mcpGrants())) {
      if (targets.contains(entry.substring(0, entry.indexOf(':'))) && !allowed.contains(entry))
        return false;
    }
    return true;
  }
}
