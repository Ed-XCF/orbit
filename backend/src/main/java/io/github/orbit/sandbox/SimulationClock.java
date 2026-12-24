package io.github.orbit.sandbox;

public interface SimulationClock {
  void advance(Engine.Command command);
}
