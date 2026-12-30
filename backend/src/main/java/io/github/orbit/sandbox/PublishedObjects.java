package io.github.orbit.sandbox;

import io.github.orbit.TopicResources;
import java.io.IOException;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@Profile("runtime")
@RequiredArgsConstructor
public class PublishedObjects {
  private final ResourceStore objects;
  private final ObjectMapper mapper;

  private record Mcp(List<TopicResources.Server> servers, List<TopicResources.Helper> helpers) {}

  public String publish(String topic, long version, TopicResources resources) throws IOException {
    var prefix = ObjectKeys.resources(topic, version);
    var key = objects.fingerprint(resources);
    var templates = new TreeMap<String, String>();
    for (var entry : resources.templates().entrySet()) {
      byte[] bytes = Base64.getDecoder().decode(entry.getValue());
      templates.put(entry.getKey(), objects.store(prefix + "templates/", bytes));
    }
    if (resources.git() != null)
      objects.putVerified(
          prefix + "templates/git-" + key, mapper.writeValueAsBytes(resources.git()));
    if (!templates.isEmpty())
      objects.putVerified(prefix + "templates/index-" + key, mapper.writeValueAsBytes(templates));
    objects.putVerified(prefix + "skills/" + key, mapper.writeValueAsBytes(resources.skills()));
    objects.putVerified(
        prefix + "mcp/" + key,
        mapper.writeValueAsBytes(new Mcp(resources.servers(), resources.helpers())));
    resources(topic, version, key);
    return key;
  }

  public record Manifest(String skillsSha256, String templateKind, String templateSha256) {}

  public Manifest manifest(String topic, long version, String key) throws IOException {
    return verified(topic, version, key).manifest();
  }

  public TopicResources resources(String topic, long version, String key) throws IOException {
    return verified(topic, version, key).resources();
  }

  private record Verified(TopicResources resources, Manifest manifest) {}

  private Verified verified(String topic, long version, String key) throws IOException {
    if (!key.matches("[0-9a-f]{64}")) throw new IOException("Invalid resource key");
    var prefix = ObjectKeys.resources(topic, version);
    var rawSkills = objects.required(prefix + "skills/" + key);
    var skills = mapper.readValue(rawSkills, TopicResources.Skill[].class);
    var mcp = mapper.readValue(objects.required(prefix + "mcp/" + key), Mcp.class);
    var templates = new TreeMap<String, String>();
    byte[] index = objects.optional(prefix + "templates/index-" + key);
    if (index != null) {
      var paths =
          mapper.readValue(
              index, new tools.jackson.core.type.TypeReference<Map<String, String>>() {});
      for (var entry : paths.entrySet()) {
        var bytes = objects.bytes(prefix + "templates/", entry.getValue());
        templates.put(entry.getKey(), Base64.getEncoder().encodeToString(bytes));
      }
    }
    var descriptor = index == null ? objects.optional(prefix + "templates/git-" + key) : null;
    var git = descriptor == null ? null : mapper.readValue(descriptor, TopicResources.Git.class);
    var resources =
        new TopicResources(List.of(skills), mcp.servers(), mcp.helpers(), templates, git);
    if (!key.equals(objects.fingerprint(resources))) throw new IOException("Corrupt resources");
    byte[] source = index == null ? descriptor : index;
    return new Verified(
        resources,
        new Manifest(
            ResourceStore.digest(rawSkills),
            index != null ? "index" : descriptor != null ? "git" : "empty",
            source == null ? null : ResourceStore.digest(source)));
  }

  public record Memory(String topic, String user, long version, List<String> preferences) {
    String path() {
      return ObjectKeys.memory(topic, user, version);
    }
  }

  public void saveMemory(Memory memory) throws IOException {
    objects.putVerified(memory.path(), mapper.writeValueAsBytes(memory.preferences()));
  }

  public List<String> memory(Memory expected) throws IOException {
    var data = objects.required(expected.path());
    var values = List.of(mapper.readValue(data, String[].class));
    if (!values.equals(expected.preferences())) throw new IOException("Memory mismatch");
    return values;
  }
}
