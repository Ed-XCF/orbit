package io.github.orbit;

/** Database names are stable enum constants. Legacy object manifests retain the original engine identifier. */
public enum EngineName {
  DSH_AGENT("dsh-agent"),
  SIMULATOR("simulator");
  private final String manifestId;

  EngineName(String manifestId) {
    this.manifestId = manifestId;
  }

  public String manifestId() {
    return manifestId;
  }
}
