// Mirror SandboxPath.validSegment. Each caller applies its own logical depth
// and length limits after removing its trusted root.
export function workspaceSegments(path: string, prefix = ""): string[] | undefined {
  if (!path.startsWith(prefix) || path !== path.normalize()) return
  const parts = path.slice(prefix.length).split("/")
  for (const part of parts) {
    if (
      part.trim() !== part ||
      part === "." ||
      part === ".." ||
      !/^[\p{L}\p{M}\p{N} ._-]{1,128}$/u.test(part)
    )
      return
  }
  return parts
}
