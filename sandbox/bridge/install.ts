// Apply once to dsh-agent 304c7a0 inside its image. Its lockfile supplies jsdiff.
import { join } from "node:path"

const expected = new Map([
  ["src/bridge.ts", "a0a3d643143b71aac5589056ea2ae3227c19844678ab7d2b0706bc93805316da"],
  ["src/http-acp.ts", "68590be8409670daf72495af27f4cc4ad94a0130a47a60b8a40fca0f5d64b0a9"],
  ["src/http.ts", "464c84bdad7cf8bc329a9b942fa37af1e32fb88ffb05deeb389e44a22ab223cd"],
  ["src/main.ts", "41e88270012427034d859ec14689a2da0c2462f41aea296f92d0e4084c5d9b81"],
  ["src/plugins.ts", "4472fa553fa510b42ac3eed7c57ad8a8804bfce7ddf88683fe33dbb8819d2f73"]
])
const { parsePatch, applyPatch } = await import(Bun.resolveSync("diff", process.cwd()))
for (const change of parsePatch(await Bun.file(join(import.meta.dir, "dsh.patch")).text())) {
  const path = change.oldFileName.slice(2)
  const source = await Bun.file(path).text()
  if (new Bun.CryptoHasher("sha256").update(source).digest("hex") !== expected.get(path)) {
    throw new Error("Incompatible DSH Agent source: " + path)
  }
  const target = applyPatch(source, change)
  if (typeof target !== "string") throw new Error("Failed to apply host patch: " + path)
  await Bun.write(path, target)
  expected.delete(path)
}
if (expected.size) throw new Error("Incomplete DSH Agent patch")
