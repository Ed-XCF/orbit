package io.github.orbit;

final class AgentEndpoints {
  private AgentEndpoints() {}

  static final String BOX = "/boxes/{box}";
  static final String SESSIONS = "/sessions";
  static final String PING = "/ping";
  static final String SUBMIT = "/sessions/{session}/runs";
  static final String RUN = "/runs/{run}";
  static final String CANCEL = "/runs/{run}/cancel";
  static final String STREAM = "/runs/{run}/events/stream";
  static final String FILES = "/files";
  static final String TERMINATE = "/terminate";
}
