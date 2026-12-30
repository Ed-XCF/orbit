package io.github.orbit.topic;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.orbit.sandbox.MemoryObjects;
import io.github.orbit.sandbox.ResourceStore;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

class OutputModeTests {
  private final JsonMapper mapper =
      JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();

  @Test
  void oldDraftIsVerifiedByItsOriginalBytesAndLoadsAsEnforced() throws IOException {
    var resources = new ResourceStore(new MemoryObjects(), mapper);
    var original =
        mapper.readTree(
            """
            {"name":"billing","image":"v1","max_active":1,"deny_input":"","deny_output":"word",
             "resources":{"skills":[],"servers":[],"helpers":[]}}
            """);
    var key = resources.saveObject("drafts/", original);
    var config = resources.load("drafts/", key, TopicCatalog.Configuration.class);
    assertThat(config.outputMode()).isEqualTo(TopicAccess.OutputMode.ENFORCE);
    assertThat(config.denyOutput()).isEqualTo("word");
  }

  @Test
  void directReleaseAndDraftShareOutputModeValues() {
    for (String mode : new String[] {"enforce", "audit", "off"}) {
      String data = "{\"output_mode\":\"" + mode + "\",\"version\":1,\"max_active\":1}";
      var release = mapper.readValue(data, TopicAdministration.Release.class);
      var draft = mapper.readValue(data, TopicCatalog.Configuration.class);
      assertThat(release.outputMode()).isEqualTo(draft.outputMode());
      assertThat(mapper.valueToTree(release).path("output_mode").asString()).isEqualTo(mode);
    }
  }
}
