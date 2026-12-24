package io.github.orbit;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

public final class TimePrecision {
  private TimePrecision() {}

  public static Instant canonical(Instant value) {
    return value.truncatedTo(ChronoUnit.MICROS);
  }
}
