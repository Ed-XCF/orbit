package io.github.orbit;

import java.time.Instant;
import java.util.Objects;

public record MicroInstant(Instant value) {
  public MicroInstant {
    Objects.requireNonNull(value, "value");
    if (value.getNano() % 1000 != 0) {
      throw new IllegalArgumentException("Timestamp must have microsecond precision");
    }
  }

  public static MicroInstant of(Instant raw) {
    return new MicroInstant(TimePrecision.canonical(raw));
  }

  public static MicroInstant ofCanonical(Instant value) {
    return new MicroInstant(value);
  }
}
