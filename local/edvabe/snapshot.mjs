// Run inside the sandbox. Open each component relative to an already pinned
// directory. A link, special file or incomplete scan must never mean deletion.
import { closeSync, constants, fstatSync, openSync, readdirSync, readFileSync } from "node:fs"

import { createHash } from "node:crypto"

const requested = process.env.ORBIT_READ
const paths = requested ? new Set(JSON.parse(requested)) : null
const entries = Object.create(null)
let size = 0
let count = 0
function visit(path, name, depth) {
  if (depth > 32) throw new Error("Snapshot tree too deep")
  const fd = openSync(path, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK)
  try {
    const stat = fstatSync(fd)
    if (stat.isDirectory()) {
      const parent = "/proc/self/fd/" + fd
      for (const child of readdirSync(parent)) {
        visit(parent + "/" + child, name + "/" + child, depth + 1)
      }
    } else {
      if (!stat.isFile() || stat.nlink !== 1 || ++count > 1000 || (size += stat.size) > 8388608)
        throw new Error("Invalid snapshot file")
      if (!paths) {
        entries[name] = createHash("sha256").update(readFileSync(fd)).digest("hex")
      } else if (paths.has(name)) {
        entries[name] = readFileSync(fd).toString("base64")
      }
    }
  } finally {
    closeSync(fd)
  }
}

visit(process.env.ORBIT_HISTORY, "history", 1)
console.log(JSON.stringify(entries))
