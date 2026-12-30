package io.github.orbit.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ResourceStoreTests {
  MemoryObjects objects;
  ResourceStore store;

  @BeforeEach
  void setUp() {
    objects = new MemoryObjects();
    store = new ResourceStore(objects, new JsonMapper());
  }

  @Test
  void largeTemplateRoundTrip() throws Exception {
    var resources =
        new io.github.orbit.TopicResources(
            List.of(),
            List.of(),
            List.of(),
            Map.of(
                "large.xlsx",
                java.util.Base64.getEncoder().encodeToString(new byte[9 * 1024 * 1024])),
            null);
    io.github.orbit.guardrail.ResourceValidation.check(resources);
    var published = new PublishedObjects(store, new JsonMapper());
    var key = published.publish("finance", 2, resources);
    assertThat(published.resources("finance", 2, key)).isEqualTo(resources);
  }

  @Test
  void gitReleaseStoresOnlySource() throws Exception {
    var git =
        new io.github.orbit.TopicResources.Git("https://git.example.com/docs.git", "release/v1");
    var resources =
        new io.github.orbit.TopicResources(List.of(), List.of(), List.of(), Map.of(), git);
    var published = new PublishedObjects(store, new JsonMapper());
    var key = published.publish("finance", 3, resources);
    assertThat(published.resources("finance", 3, key)).isEqualTo(resources);
    var manifest = published.manifest("finance", 3, key);
    assertThat(manifest.templateKind()).isEqualTo("git");
    assertThat(manifest.templateSha256()).isEqualTo(store.fingerprint(git));
    assertThat(objects.data.keySet()).filteredOn(p -> p.contains("/templates/")).hasSize(1);
  }

  @Test
  void templateBytesArePublishedByVersion() throws Exception {
    var mapper = new JsonMapper();
    var resources =
        mapper.readValue(
            """
            {"skills":[],"servers":[],"helpers":[],"templates":{"财务/a.xlsx":"AP8="}}
            """,
            io.github.orbit.TopicResources.class);
    var published = new PublishedObjects(store, mapper);
    var key = published.publish("kefu", 3, resources);
    assertThat(
            objects.get(
                "topics/kefu/resources/3/templates/" + ResourceStore.digest(new byte[] {0, -1})))
        .containsExactly(0, -1);
    assertThat(published.resources("kefu", 3, key)).isEqualTo(resources);
    var index = "topics/kefu/resources/3/templates/index-" + key;
    var manifest = published.manifest("kefu", 3, key);
    assertThat(manifest.templateKind()).isEqualTo("index");
    assertThat(manifest.templateSha256()).isEqualTo(ResourceStore.digest(objects.get(index)));
    assertThat(manifest.skillsSha256()).isEqualTo(store.fingerprint(resources.skills()));
    objects.data.remove(index);
    assertThatThrownBy(() -> published.manifest("kefu", 3, key)).isInstanceOf(IOException.class);
  }

  @Test
  void releaseIsCompleteOnlyWithBothVerifiedParts() throws Exception {
    var resources = new io.github.orbit.TopicResources(List.of(), List.of(), List.of());
    var published = new PublishedObjects(store, new JsonMapper());
    var key = published.publish("kefu", 3, resources);
    assertThat(published.resources("kefu", 3, key)).isEqualTo(resources);
    assertThat(published.manifest("kefu", 3, key).templateKind()).isEqualTo("empty");
    assertThat(objects.data.keySet())
        .containsExactlyInAnyOrder(
            "topics/kefu/resources/3/skills/" + key, "topics/kefu/resources/3/mcp/" + key);
    objects.data.remove("topics/kefu/resources/3/skills/" + key);
    assertThatThrownBy(() -> published.resources("kefu", 3, key)).isInstanceOf(IOException.class);
  }
}
