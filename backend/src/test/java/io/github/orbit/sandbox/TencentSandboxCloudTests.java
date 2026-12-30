package io.github.orbit.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import io.github.orbit.sandbox.SandboxCloud.Instance;
import io.github.orbit.sandbox.SandboxCloud.State;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseActions;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

class TencentSandboxCloudTests {
  private final RestClient.Builder http = RestClient.builder();
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(http).build();
  private final Clock clock = Clock.fixed(Instant.ofEpochSecond(1767225600L), ZoneOffset.UTC);
  private final SandboxCloud cloud = adapter(true);

  private SandboxCloud adapter(boolean enabled) {
    return new TencentSandboxCloud(
        http.build(),
        new JsonMapper(),
        clock,
        enabled,
        "ap-test",
        "tool",
        "key",
        "secret",
        "role",
        "qcs::ags:ap-test:uin/1:sandbox/{id}",
        "wss://{id}.example.org/acp",
        "https://private.example.org/{id}/cancel");
  }

  @AfterEach
  void verify() {
    server.verify();
  }

  private ResponseActions ags(String operation) {
    return server
        .expect(requestTo("https://ags.tencentcloudapi.com/"))
        .andExpect(header("X-TC-Action", operation))
        .andExpect(header("X-TC-Version", "2025-09-20"))
        .andExpect(header("X-TC-Region", "ap-test"));
  }

  @Test
  void trafficOnlyAndSignsExactWireBytes() {
    ags("AcquireSandboxInstanceToken")
        .andExpect(
            header(
                "Authorization",
                "TC3-HMAC-SHA256 Credential=key/2026-01-01/ags/tc3_request,"
                    + " SignedHeaders=content-type;host;x-tc-action,"
                    + " Signature=b7772c7cdb7930d436b85dc1b8ffb95c6bb5ce199b923e97692820060f97ccbf"))
        .andRespond(
            withSuccess(
                """
                {"Response":{"Token":"management","TrafficToken":"traffic"}}
                """,
                MediaType.APPLICATION_JSON));
    var connection = cloud.connect("ins-1");
    assertThat(connection.wssUrl()).isEqualTo("wss://ins-1.example.org/acp");
    assertThat(connection.trafficToken()).isEqualTo("traffic");
  }

  @Test
  void missingTrafficTokenDoesNotExposeManagementToken() {
    ags("AcquireSandboxInstanceToken")
        .andRespond(
            withSuccess(
                """
                {"Response":{"Token":"management"}}
                """,
                MediaType.APPLICATION_JSON));
    assertThatThrownBy(() -> cloud.connect("ins-1"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageNotContaining("management");
  }

  @Test
  void createsTokenProtectedSandboxWithIdempotencyAndBootstrapEnvironment() {
    ags("StartSandboxInstance")
        .andExpect(
            content()
                .json(
                    """
                    {"ToolId":"tool","AuthMode":"TOKEN","Timeout":"15m","ClientToken":"box",
                    "CustomConfiguration":{"Image":"image","Env":[{"Name":"SESSION","Value":"abc"},{"Name":"ORBIT_CREATION_ID","Value":"box"}]}}
                    """))
        .andRespond(
            withSuccess(
                """
                {"Response":{"Instance":{"InstanceId":"ins-1","Status":"RUNNING"}}}
                """,
                MediaType.APPLICATION_JSON));
    assertThat(cloud.create("box", "image", Map.of("SESSION", "abc")))
        .isEqualTo(new Instance("ins-1", State.RUNNING));
  }

  @Test
  void identifiesAmbiguousStartViaOriginalEnvironmentAcrossPages() {
    ags("DescribeSandboxInstanceList")
        .andRespond(
            withSuccess(
                """
                {"Response":{"NextToken":"page","InstanceSet":[{"InstanceId":"other","Status":"RUNNING"}]}}
                """,
                MediaType.APPLICATION_JSON));
    ags("DescribeSandboxInstanceList")
        .andExpect(jsonPath("$.NextToken").value("page"))
        .andRespond(
            withSuccess(
                """
                {"Response":{"InstanceSet":[{"InstanceId":"ins-1","Status":"STARTING","CustomConfiguration":{"Env":[{"Name":"ORBIT_CREATION_ID","Value":"box"}]}}]}}
                """,
                MediaType.APPLICATION_JSON));
    assertThat(cloud.describe("box", null)).isEqualTo(new Instance("ins-1", State.STARTING));
  }

  @Test
  void ambiguousStartWithNoVisibleInstanceDoesNotReleaseCapacity() {
    ags("DescribeSandboxInstanceList")
        .andRespond(
            withSuccess(
                """
                {"Response":{"InstanceSet":[]}}
                """,
                MediaType.APPLICATION_JSON));
    assertThat(cloud.describe("box", null).state()).isEqualTo(State.UNKNOWN);
  }

  @Test
  void failedLookupDoesNotReleaseCapacity() {
    ags("DescribeSandboxInstanceList")
        .andRespond(
            withSuccess(
                """
                {"Response":{"Error":{"Code":"RequestLimitExceeded"}}}
                """,
                MediaType.APPLICATION_JSON));
    assertThatThrownBy(() -> cloud.describe("box", "ins-1"))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void stopTargetsOnlyRequestedInstanceAndRequiresConfirmation() {
    ags("StopSandboxInstance")
        .andExpect(jsonPath("$.InstanceId").value("ins-1"))
        .andRespond(
            withSuccess(
                """
                {"Response":{"RequestId":"request"}}
                """,
                MediaType.APPLICATION_JSON));
    ags("DescribeSandboxInstanceList")
        .andExpect(jsonPath("$.InstanceIds[0]").value("ins-1"))
        .andRespond(
            withSuccess(
                """
                {"Response":{"InstanceSet":[{"InstanceId":"ins-1","Status":"STOPPED"}]}}
                """,
                MediaType.APPLICATION_JSON));
    cloud.stop("ins-1");
    assertThat(cloud.describe("box", "ins-1").state()).isEqualTo(State.STOPPED);
  }

  @Test
  void stsIsRestrictedToSpecificResourceAndUpdateAction() {
    server
        .expect(requestTo("https://sts.tencentcloudapi.com/"))
        .andExpect(header("X-TC-Action", "AssumeRole"))
        .andExpect(header("X-TC-Version", "2018-08-13"))
        .andExpect(jsonPath("$.DurationSeconds").value(7200))
        .andExpect(jsonPath("$.RoleArn").value("role"))
        .andExpect(
            req -> {
              var mapper = new JsonMapper();
              var encoded =
                  mapper
                      .readTree(((MockClientHttpRequest) req).getBodyAsBytes())
                      .path("Policy")
                      .asString();
              assertThat(mapper.readTree(URLDecoder.decode(encoded, StandardCharsets.UTF_8)))
                  .isEqualTo(
                      mapper.readTree(
                          """
                          {"version":"2.0","statement":[{"effect":"allow","action":["ags:UpdateSandboxInstance"],"resource":["qcs::ags:ap-test:uin/1:sandbox/ins-1"]}]}
                          """));
            })
        .andRespond(
            withSuccess(
                """
                {"Response":{"Credentials":{"TmpSecretId":"id","TmpSecretKey":"sk","Token":"token"},"ExpiredTime":1767232800}}
                """,
                MediaType.APPLICATION_JSON));
    assertThat(cloud.issue("ins-1"))
        .isEqualTo(new SandboxCloud.Sts("id", "sk", "token", 1767232800L));
  }

  @Test
  void cancelsViaPrivateManagementEndpoint() {
    server
        .expect(requestTo("https://private.example.org/ins-1/cancel"))
        .andExpect(jsonPath("$.taskId").value("task"))
        .andRespond(withSuccess());
    cloud.cancel("ins-1", "task");
  }

  @Test
  void disabledCloudDoesNotSendRequests() {
    var disabled = adapter(false);
    assertThatThrownBy(() -> disabled.connect("ins-1")).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> disabled.cancel("ins-1", "task"))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void definitiveAdmissionRejectionHasNoLiveInstance() {
    ags("StartSandboxInstance")
        .andRespond(
            withSuccess(
                """
                {"Response":{"Error":{"Code":"RequestLimitExceeded"}}}
                """,
                MediaType.APPLICATION_JSON));
    assertThat(cloud.create("box", "image", Map.of())).isEqualTo(new Instance(null, State.STOPPED));
  }

  @Test
  void inconsistentEmptyPageCannotReleaseCapacity() {
    ags("DescribeSandboxInstanceList")
        .andRespond(
            withSuccess(
                """
                {"Response":{"InstanceSet":[],"TotalCount":0,"NextToken":"another-page"}}
                """,
                MediaType.APPLICATION_JSON));
    assertThatThrownBy(() -> cloud.describe("box", "ins-1"))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void doesNotReturnExpiredTrafficToken() {
    ags("AcquireSandboxInstanceToken")
        .andRespond(
            withSuccess(
                """
                {"Response":{"TrafficToken":"expired","ExpiresAt":"2025-12-31T23:59:59Z"}}
                """,
                MediaType.APPLICATION_JSON));
    assertThatThrownBy(() -> cloud.connect("ins-1")).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void interruptedCreatePreservesInterruptAndDoesNotAssertTermination() {
    ags("StartSandboxInstance")
        .andRespond(withException(new IOException(new InterruptedException())));
    try {
      assertThatThrownBy(() -> cloud.create("box", "image", Map.of()))
          .isInstanceOf(RuntimeException.class);
      assertThat(Thread.currentThread().isInterrupted()).isTrue();
    } finally {
      Thread.interrupted();
    }
  }
}
