package io.github.orbit;

public final class Constants {
  private Constants() {}

  public static final class Headers {
    public static final String X_REQUEST_ID = "X-Request-ID";
    public static final String X_USER_ID = "X-User-Id";
    public static final String IDEMPOTENCY_KEY = "Idempotency-Key";

    public static final String LAST_EVENT_ID = "Last-Event-ID";

    private Headers() {}
  }
}
