package io.github.orbit.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class SnapshotStoreTests {
  @TempDir Path root;
  SnapshotStore store;

  @BeforeEach
  void setUp() {
    var config = new SnapshotStore.Storage();
    config.setObjectRoot(root);
    store = new SnapshotStore(config, new JsonMapper());
  }

  SnapshotStore.Snapshot snapshot(String parent, Map<String, String> files) {
    return new SnapshotStore.Snapshot(
        "s_one",
        "r_" + UUID.randomUUID().toString().replace("-", ""),
        parent,
        "指令",
        "结果",
        "dsh-agent",
        1,
        Engine.Result.COMPLETED,
        files,
        4,
        List.of());
  }

  @Test
  void restoresPriorSnapshotsWithoutQuotaSamples() throws Exception {
    var metadata = new JsonMapper().valueToTree(snapshot(null, Map.of()));
    ((tools.jackson.databind.node.ObjectNode) metadata)
        .putArray("probes")
        .addObject()
        .put("operation", "CPU")
        .put("amount", 1);
    var key =
        store.saveObject(
            Map.of(
                "metadata",
                metadata,
                "entries",
                Map.of("history/messages.json", store.saveObject(List.of()))));
    assertThat(store.read(key, "s_one").probes()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "worktree/../history/key",
        "worktree/./a.txt",
        "worktree//b",
        "/worktree/root",
        "worktree/a\\b",
        "memory/other.txt",
        "worktree/secret\n.txt",
        "worktree/%2e%2e/private"
      })
  void unsafePathCannotEnterRecoveryPoint(String path) {
    var invalid = snapshot(null, Map.of("history/messages.json", "[]", path, "untrusted"));
    assertThatThrownBy(() -> store.stage(invalid)).isInstanceOf(IOException.class);
  }

  @Test
  void filesAreVersionedIndependentlyAndCorruptionStopsRestore() throws Exception {
    var original =
        store.stage(
            snapshot(
                null,
                Map.of("history/messages.json", "[]", "worktree/财务/报告.txt", "file-content-only")));
    var newer =
        store.stage(
            snapshot(
                original.key(),
                Map.of("history/messages.json", "[1]", "worktree/财务/报告.txt", "file-content-only")));
    var deleted = store.stage(snapshot(newer.key(), Map.of("history/messages.json", "[2]")));
    assertThat(store.read(deleted.key(), "s_one").files()).doesNotContainKey("worktree/财务/报告.txt");
    assertThat(Files.readString(root.resolve(newer.key()))).doesNotContain("file-content-only");
    try (var paths = Files.list(root)) {
      var versions =
          paths
              .filter(
                  p -> {
                    try {
                      return Files.readString(p).equals("file-content-only");
                    } catch (IOException ex) {
                      throw new java.io.UncheckedIOException(ex);
                    }
                  })
              .toList();
      assertThat(versions).hasSize(1);
      Files.writeString(versions.getFirst(), "oops");
    }
    assertThatThrownBy(() -> store.read(original.key(), "s_one")).isInstanceOf(IOException.class);
    assertThatThrownBy(() -> store.read(newer.key(), "s_one")).isInstanceOf(IOException.class);
    assertThat(store.read(deleted.key(), "s_one").files()).hasSize(1);
  }
}
