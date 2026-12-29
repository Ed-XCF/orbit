package io.github.orbit.sandbox;

import static io.github.orbit.sandbox.LocalPlatform.checked;

import io.github.orbit.AgentExchange;
import io.github.orbit.EngineName;
import java.io.IOException;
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

  private final LocalPlatform platform;

  public EngineName name() {
    return EngineName.DSH_AGENT;
  }

  @Override
  public boolean running(Command command) {
    var current = report(command, checked(agent.query(command.sandboxId(), command.runId())));
    return current.started() && current.result() == Result.RUNNING && !current.denied();
  }

  public boolean prepare(String box, Setup setup) throws IOException {
    try {
      if (!platform.connect(box, setup)) return false;
      var expected = new AgentExchange.Ready(box, setup.sessionId(), setup.sessionId(), true);
      if (!setup.warm()) {
        var init =
            new AgentExchange.Setup(
                box,
                setup.sessionId(),
                setup.sessionId(),
                setup.resume() ? AgentExchange.Mode.RESUME : AgentExchange.Mode.NEW);
        if (!expected.equals(checked(agent.open(box, init))))
          throw new InvalidResponse("Initialization mismatch");
      }
      if (!expected.equals(checked(agent.ping(box)))) throw new InvalidResponse("Binding mismatch");
      return true;
    } catch (HttpClientErrorException.Conflict conflict) {
      if ("rebuild_required"
          .equals(json.readTree(conflict.getResponseBodyAsString()).path("code").asString()))
        throw new RebuildRequired();
      throw conflict;
    } catch (HttpClientErrorException.Forbidden
        | HttpClientErrorException.UnprocessableContent rejected) {
      return false;
    }
  }

  public Map<String, String> files(String box, Map<String, String> previous) {
    return platform.files(box, previous);
  }

  public void terminate(String box) {
    platform.terminate(box);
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
        checked(agent.stream(c.sandboxId(), c.runId(), 0, 1))
            .replace("\r\n", "\n")
            .split("\n\n")[0];
    String prefix = "id: 1\nevent: execution.started\ndata: ";
    if (!first.startsWith(prefix)
        || !c.runId().equals(json.readValue(first.substring(prefix.length()), Data.class).runId()))
      throw new InvalidResponse("Missing start");
    return new Report(Result.RUNNING, true, List.of(), 1);
  }

  public Report cancel(Command c) {
    return report(c, checked(agent.cancel(c.sandboxId(), c.runId())));
  }

  private Report report(Command c, AgentExchange.State state) {
    if (!c.runId().equals(state.runId())
        || state.result() == null
        || state.started() == null
        || (!state.started() && AgentExchange.Result.CANCELLED != state.result()))
      throw new InvalidResponse("Invalid engine receipt");
    return new Report(
        Result.valueOf(state.result().name()),
        state.started(),
        List.of(),
        state.lastEventId(),
        Boolean.TRUE.equals(state.denied()),
        state.violation(),
        state.probes() == null ? List.of() : state.probes());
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
    } catch (HttpClientErrorException.Conflict e) {
      if ("execution_unknown"
          .equals(json.readTree(e.getResponseBodyAsString()).path("code").asString()))
        throw new ExecutionUnknown();
      throw e;
    }
    var status = report(c, state);
    if (!status.started() || status.result() != Result.RUNNING) return Optional.of(status);
    if (cursor == 0 && status.result() == Result.RUNNING) return Optional.of(started(c));
    // Request a finite, ordered SSE batch. Text remains replayable from the
    // last safe cursor until the entire response has passed output checks.
    if (status.result() == Result.RUNNING && status.lastEventId() == cursor)
      return Optional.of(status);
    return Optional.of(receive(c, status, cursor));
  }

  @Override
  public Report collect(Command c, long cursor) {
    var status = query(c, cursor).orElseThrow(ExecutionUnknown::new);
    if (!status.started() || status.result() == Result.RUNNING) throw new ExecutionUnknown();
    return receive(c, status, cursor);
  }

  private Report receive(Command c, Report status, long cursor) {
    try {
      var response = agent.stream(c.sandboxId(), c.runId(), cursor, status.lastEventId());
      if (response.getBody() == null) throw new EventGap(cursor + 1);
      return decode(c.runId(), status, cursor, checked(response));
    } catch (HttpClientErrorException.Gone unavailable) {
      throw new EventGap(cursor + 1);
    }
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
          || !lines[2].startsWith("data: ")) throw new InvalidResponse("Invalid event");
      long id = Long.parseLong(lines[0].substring(4));
      var data = json.readValue(lines[2].substring(6), Data.class);
      if (!run.equals(data.runId())) throw new InvalidResponse("Wrong run");
      if (id <= cursor) continue;
      if (id != ++cursor) throw new EventGap(cursor);
      if (id == 1 && lines[1].equals("event: execution.started"))
        fragments.add(new Fragment(id, ""));
      else if (lines[1].equals("event: message.delta") && data.text() != null)
        fragments.add(new Fragment(id, data.text()));
      else if (lines[1].equals("event: execution.ended") && data.result() == status.result())
        ended = true;
      else throw new InvalidResponse("Invalid event kind");
    }
    if (ended != (status.result() != Result.RUNNING) || cursor != status.lastEventId())
      throw new EventGap(cursor + 1);
    return new Report(
        status.result(),
        true,
        fragments,
        cursor,
        status.denied(),
        status.violation(),
        status.probes());
  }
}
