package io.github.orbit.sandbox;

import io.github.orbit.AgentExchange;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import tools.jackson.databind.ObjectMapper;

@Service
@Profile("local")
@RequiredArgsConstructor
class RemoteEngine implements Engine {
  private final AgentExchange agent;
  private final ObjectMapper json;

  private static <T> T checked(org.springframework.http.ResponseEntity<T> response) {
    org.springframework.util.Assert.state(
        response.getStatusCode().is2xxSuccessful() && response.getBody() != null,
        "Invalid sandbox response");
    return response.getBody();
  }

  public String name() {
    return "dsh-agent";
  }

  public boolean prepare(String box, Setup setup) {
    try {
      var ready =
          checked(
              agent.open(
                  box,
                  new AgentExchange.Setup(
                      setup.sessionId(),
                      setup.userId(),
                      setup.topicId(),
                      setup.version(),
                      setup.image(),
                      setup.skills(),
                      setup.audience(),
                      setup.memory(),
                      setup.files())));
      if (!ready.ready()
          || !box.equals(ready.sandboxId())
          || !setup.sessionId().equals(ready.sessionId())
          || !ready.equals(checked(agent.ping(box))))
        throw new IllegalStateException("Binding mismatch");
      return true;
    } catch (HttpClientErrorException.Forbidden
        | HttpClientErrorException.UnprocessableContent rejected) {
      return false;
    }
  }

  public Map<String, String> files(String box) {
    var files = checked(agent.files(box));
    if (!files.containsKey("history/messages.json")
        || files.size() > 1000
        || files.keySet().stream()
            .anyMatch(k -> !k.matches("(history|worktree)/[a-zA-Z0-9_-]+[.][a-z]+"))
        || files.values().stream().mapToLong(String::length).sum() > 8388608)
      throw new IllegalStateException("Invalid file manifest");
    return files;
  }

  public void terminate(String box) {
    if (!Boolean.TRUE.equals(checked(agent.terminate(box)).terminated()))
      throw new IllegalStateException("Termination unconfirmed");
  }

  public Report submit(Command c) {
    var accepted =
        report(
            c,
            checked(
                agent.start(
                    c.sandboxId(),
                    c.sessionId(),
                    new AgentExchange.Submission(c.runId(), c.input()))));
    return accepted.result() == Result.RUNNING ? started(c) : accepted;
  }

  private Report started(Command c) {
    String first =
        checked(agent.stream(c.sandboxId(), c.runId(), 0)).replace("\r\n", "\n").split("\n\n")[0];
    String prefix = "id: 1\nevent: execution.started\ndata: ";
    if (!first.startsWith(prefix)
        || !c.runId().equals(json.readValue(first.substring(prefix.length()), Data.class).runId()))
      throw new IllegalStateException("Missing start");
    return new Report(Result.RUNNING, true, List.of(), 1);
  }

  public Report cancel(Command c) {
    return report(c, checked(agent.cancel(c.sandboxId(), c.runId())));
  }

  private Report report(Command c, AgentExchange.State state) {
    if (!c.runId().equals(state.runId())
        || state.result() == null
        || state.started() == null
        || (!state.started() && !Result.CANCELLED.name().equals(state.result())))
      throw new IllegalStateException("Invalid engine receipt");
    return new Report(
        Result.valueOf(state.result()), state.started(), List.of(), state.lastEventId());
  }

  public Optional<Report> query(Command c, long cursor) {
    AgentExchange.State state;
    try {
      state = checked(agent.query(c.sandboxId(), c.runId()));
    } catch (HttpClientErrorException.NotFound e) {
      if ("run_not_accepted"
          .equals(json.readTree(e.getResponseBodyAsString()).path("code").asString()))
        return Optional.empty();
      throw e;
    }
    var status = report(c, state);
    if (!status.started()) return Optional.of(status);
    if (cursor == 0 && status.result() == Result.RUNNING) return Optional.of(started(c));
    if (status.result() == Result.RUNNING) return Optional.of(status);
    return Optional.of(
        decode(c.runId(), status, cursor, checked(agent.stream(c.sandboxId(), c.runId(), cursor))));
  }

  private record Data(String runId, String text, Result result) {}

  private Report decode(String run, Report status, long cursor, String stream) {
    var fragments = new ArrayList<Fragment>();
    boolean ended = false;
    for (String frame : stream.replace("\r\n", "\n").split("\n\n")) {
      var lines = frame.split("\n");
      if (ended
          || lines.length != 3
          || !lines[0].startsWith("id: ")
          || !lines[2].startsWith("data: ")) throw new IllegalStateException("Invalid event");
      long id = Long.parseLong(lines[0].substring(4));
      var data = json.readValue(lines[2].substring(6), Data.class);
      if (!run.equals(data.runId())) throw new IllegalStateException("Wrong run");
      if (id <= cursor) continue;
      if (id != ++cursor) throw new IllegalStateException("Event gap");
      if (id == 1 && lines[1].equals("event: execution.started"))
        fragments.add(new Fragment(id, ""));
      else if (lines[1].equals("event: message.delta") && data.text() != null)
        fragments.add(new Fragment(id, data.text()));
      else if (lines[1].equals("event: execution.ended") && data.result() == status.result())
        ended = true;
      else throw new IllegalStateException("Invalid event kind");
    }
    if (!ended || cursor != status.lastEventId())
      throw new IllegalStateException("Incomplete stream");
    return new Report(status.result(), true, fragments, cursor);
  }
}
