package io.github.orbit;

/** Database names are stable enum constants. Object manifests use the engine identifier. */
public enum EngineName {
  DSH_AGENT("dsh-agent");
  private final String manifestId;

  EngineName(String manifestId) {
    this.manifestId = manifestId;
  }

  public String manifestId() {
    return manifestId;
  }
}
