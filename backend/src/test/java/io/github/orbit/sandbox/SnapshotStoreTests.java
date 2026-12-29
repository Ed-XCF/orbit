package io.github.orbit.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class SnapshotStoreTests {
  final ObjectKeys.Session scope = new ObjectKeys.Session("kefu", "alice", "s_one");
  MemoryObjects objects;
  SnapshotStore store;

  @BeforeEach
  void setUp() {
    objects = new MemoryObjects();
    store = new SnapshotStore(objects, new JsonMapper());
  }

  SnapshotStore.Snapshot snapshot(String parent, Map<String, String> files) {
    return snapshot(parent, files, "结果");
  }

  SnapshotStore.Snapshot snapshot(String parent, Map<String, String> files, String output) {
    return new SnapshotStore.Snapshot(
        "s_one",
        "r_" + UUID.randomUUID().toString().replace("-", ""),
        parent,
        "指令",
        output,
        "dsh-agent",
        1,
        Engine.Result.COMPLETED,
        files,
        4,
        List.of());
  }

  @Test
  void largeHistoryRoundTrip() throws Exception {
    var id = UUID.randomUUID().toString();
    var state = "{\"sessionId\":\"" + id + "\"}";
    var path = "history/native/project/" + id + "/0.jsonl";
    var log = "{\"message\":\"hello\"}\n".repeat(450000);
    var compressed =
        java.util.Base64.getEncoder()
            .encodeToString(com.github.luben.zstd.Zstd.compress(log.getBytes()));
    for (var files :
        List.of(
            Map.of("history/orbit.json", state, path, log),
            Map.of("history/orbit.json", state, path + ".zstd", compressed))) {
      var key = store.save(scope, snapshot(null, files));
      assertThat(store.read(key, scope).files()).isEqualTo(files);
    }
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
    assertThat(objects.data.keySet()).filteredOn(p -> p.contains("/templates/")).hasSize(1);
  }

  @Test
  void credentialsNeverReachImmutableHistoryOrReceipts() throws Exception {
    var files = Map.of("history/orbit.json", "{}");
    var original = snapshot(null, files, "Bearer sensitive-value");
    var saved = store.stage(scope, original).snapshot();
    assertThat(saved.output()).isEqualTo(io.github.orbit.CredentialCheck.BLOCKED);
    assertThat(new io.github.orbit.guardrail.Guardrails().reject(saved.output())).isTrue();
    assertThat(store.uploaded(original.runId(), scope).orElseThrow().snapshot()).isEqualTo(saved);
    assertThat(objects.data.values())
        .allMatch(bytes -> !new String(bytes).contains("sensitive-value"));
  }

  @Test
  void unsafeExtraHistoryFailsBeforeAnyObjectWrite() {
    var files = Map.of("history/orbit.json", "{}", "history/state.txt", "token=private-value");
    assertThatThrownBy(() -> store.save(scope, snapshot(null, files)))
        .isInstanceOf(IOException.class);
    assertThat(objects.data).isEmpty();
  }

  @Test
  void nativeHistoryPreservesCompressedBytesAndChecksDecodedCredentials() throws Exception {
    var id = UUID.randomUUID().toString();
    var state = "{\"sessionId\":\"" + id + "\"}";
    var path = "history/native/project/" + id + "/0.jsonl.zstd";
    var encoder = java.util.Base64.getEncoder();
    var raw = com.github.luben.zstd.Zstd.compress("{\"text\":\"你好\"}\n".getBytes());
    var files = Map.of("history/orbit.json", state, path, encoder.encodeToString(raw));
    var key = store.save(scope, snapshot(null, files));
    assertThat(objects.get(scope.history() + SnapshotStore.digest(raw))).containsExactly(raw);
    assertThat(store.read(key, scope).files()).isEqualTo(files);
    var secret = com.github.luben.zstd.Zstd.compress("Bearer private-data".getBytes());
    var unsafe = Map.of("history/orbit.json", state, path, encoder.encodeToString(secret));
    assertThatThrownBy(() -> store.save(scope, snapshot(null, unsafe)))
        .isInstanceOf(IOException.class);
    assertThat(objects.get(scope.history() + SnapshotStore.digest(secret))).isNull();
    assertThatThrownBy(() -> store.save(scope, snapshot(null, Map.of("history/orbit.json", state))))
        .isInstanceOf(IOException.class);
  }

  @Test
  void sessionObjectsFollowTheDocumentedTree() throws Exception {
    var upload = store.stage(scope, snapshot(null, Map.of("history/orbit.json", "{}")));
    String base = "topics/kefu/users/alice/sessions/s_one/";
    assertThat(objects.data.keySet()).allMatch(key -> key.startsWith(base));
    for (String folder : List.of("history", "snapshots"))
      assertThat(objects.data.keySet()).anyMatch(key -> key.startsWith(base + folder + "/"));
    assertThat(upload.snapshot().files()).containsOnlyKeys("history/orbit.json");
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
                "topics/kefu/resources/3/templates/" + SnapshotStore.digest(new byte[] {0, -1})))
        .containsExactly(0, -1);
    assertThat(published.resources("kefu", 3, key)).isEqualTo(resources);
  }

  @Test
  void releaseIsCompleteOnlyWithBothVerifiedParts() throws Exception {
    var resources = new io.github.orbit.TopicResources(List.of(), List.of(), List.of());
    var published = new PublishedObjects(store, new JsonMapper());
    var key = published.publish("kefu", 3, resources);
    assertThat(published.resources("kefu", 3, key)).isEqualTo(resources);
    assertThat(objects.data.keySet())
        .containsExactlyInAnyOrder(
            "topics/kefu/resources/3/skills/" + key, "topics/kefu/resources/3/mcp/" + key);
    objects.data.remove("topics/kefu/resources/3/skills/" + key);
    assertThatThrownBy(() -> published.resources("kefu", 3, key)).isInstanceOf(IOException.class);
  }

  @Test
  void firstReceiptWinsAndMissingReceiptsAreNotFailures() throws Exception {
    var first = snapshot(null, Map.of("history/orbit.json", "{}"));
    assertThat(store.uploaded(first.runId(), scope)).isEmpty();
    var committed = store.stage(scope, first);
    assertThat(
            store.stage(
                scope, first.withFiles(Map.of("history/orbit.json", "{}", "history/status", "1"))))
        .isEqualTo(committed);
    var other = new ObjectKeys.Session("kefu", "../alice", "s_one");
    assertThat(other.snapshots())
        .isEqualTo("topics/kefu/users/~Li4vYWxpY2U/sessions/s_one/snapshots/");
    assertThat(store.uploaded(first.runId(), other)).isEmpty();
    assertThatThrownBy(() -> store.read(committed.key(), other)).isInstanceOf(IOException.class);
  }

  @Test
  void rejectsNonNativeSnapshots() throws Exception {
    var files = Map.of("history/messages.json", "[]");
    assertThatThrownBy(() -> store.save(scope, snapshot(null, files)))
        .isInstanceOf(IOException.class);
    var key =
        store.saveObject(
            scope.snapshots(),
            Map.of(
                "metadata", snapshot(null, Map.of()),
                "entries",
                    Map.of("history/messages.json", store.saveObject(scope.history(), List.of()))));
    assertThatThrownBy(() -> store.read(key, scope)).isInstanceOf(IOException.class);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "worktree/templates/artifacts/a",
        "worktree/temp.txt",
        "artifacts/report.txt",
        "history/../history/key",
        "history/./a.txt",
        "history//b",
        "/history/root",
        "history/a\\b",
        "memory/other.txt",
        "history/secret\n.txt",
        "history/%2e%2e/private"
      })
  void unsafePathCannotEnterRecoveryPoint(String path) {
    var invalid = snapshot(null, Map.of("history/orbit.json", "{}", path, "YQ=="));
    assertThatThrownBy(() -> store.stage(scope, invalid)).isInstanceOf(IOException.class);
  }

  @Test
  void filesAreVersionedIndependentlyAndCorruptionStopsRestore() throws Exception {
    var original =
        store.stage(
            scope,
            snapshot(
                null,
                Map.of(
                    "history/orbit.json", "{}", "history/引擎/context.json", "file-content-only")));
    var newer =
        store.stage(
            scope,
            snapshot(
                original.key(),
                Map.of(
                    "history/orbit.json",
                    "{}",
                    "history/status",
                    "1",
                    "history/引擎/context.json",
                    "file-content-only")));
    var deleted = store.stage(scope, snapshot(newer.key(), Map.of("history/orbit.json", "{}")));
    assertThat(store.read(deleted.key(), scope).files())
        .doesNotContainKey("history/引擎/context.json");
    assertThat(new String(objects.get(scope.snapshots() + newer.key())))
        .doesNotContain("file-content-only");
    var content = "file-content-only".getBytes();
    var key = scope.history() + SnapshotStore.digest(content);
    assertThat(objects.get(key)).isEqualTo(content);
    objects.data.put(key, "oops".getBytes());
    assertThatThrownBy(() -> store.read(original.key(), scope)).isInstanceOf(IOException.class);
    assertThatThrownBy(() -> store.read(newer.key(), scope)).isInstanceOf(IOException.class);
    assertThat(store.read(deleted.key(), scope).files()).hasSize(1);
  }
}
