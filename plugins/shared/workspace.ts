import { sha256 } from "./digest.ts"
import { lstat, mkdir, mkdtemp, readdir, rename, rm, writeFile } from "node:fs/promises"
import { dirname, join, resolve } from "node:path"
import { execFile } from "node:child_process"
import { promisify } from "node:util"
import type { Manifest, Store } from "./types.ts"
import { workspaceSegments } from "./workspace-path.ts"

type Source = Pick<Store, "get"> & { getBytes(key: string): Promise<Uint8Array | undefined> }

function checkPath(name: string) {
  const parts = workspaceSegments(name)
  if (!parts || name.length > 493 || parts.length > 30) throw Error("Invalid template path")
}

async function checkout(stage: string, raw: string) {
  const { url, branch } = JSON.parse(raw)
  if (
    typeof url !== "string" ||
    !/^https:\/\/[a-zA-Z0-9.-]+(:[0-9]{1,5})?(\/[a-zA-Z0-9._~-]+)+\/?$/.test(url) ||
    typeof branch !== "string" ||
    branch.startsWith("-") ||
    !/^[-\p{L}\p{N}_.+/]+$/u.test(branch)
  )
    throw Error("Invalid Git descriptor")
  await promisify(execFile)(
    "git",
    [
      "-c",
      "http.followRedirects=false",
      "clone",
      "--depth=1",
      "--single-branch",
      "--branch",
      branch,
      "--",
      url,
      stage,
    ],
    {
      timeout: 60000,
      env: {
        PATH: "/usr/bin:/bin",
        GIT_CONFIG_NOSYSTEM: "1",
        GIT_CONFIG_GLOBAL: "/dev/null",
        GIT_TERMINAL_PROMPT: "0",
        GIT_ALLOW_PROTOCOL: "https",
      },
    },
  )
  await rm(join(stage, ".git"), { recursive: true, force: true })
  for (const path of await readdir(stage, { recursive: true })) {
    const stat = await lstat(join(stage, path))
    if (!stat.isDirectory() && !stat.isFile()) throw Error("Invalid template file")
  }
}

// Stage on the same volume. Never merge an upload into user-controlled paths.
export async function initializeTemplates(
  root: string,
  prefix: string,
  id: string | null,
  store: Source,
  manifest?: Manifest | null,
  marker?: string,
) {
  if (!root.startsWith("/") || resolve(root) === "/" || !(await lstat(root)).isDirectory())
    throw Error("Invalid workspace")
  if (marker && (await Bun.file(marker).exists())) return
  const dir = prefix + "templates/"
  if (id && !manifest) throw Error("Missing template manifest")
  let source: string | undefined
  if (id && manifest && manifest.template_kind !== "empty") {
    source = await store.get(dir + manifest.template_kind + "-" + id)
    if (!source || sha256(source) !== manifest.template_sha256)
      throw Error("Missing or corrupt template metadata")
  }
  const stage = await mkdtemp(join(root, ".orbit-"))
  try {
    if (source && manifest?.template_kind === "git") await checkout(stage, source)
    else if (source) {
      const files = JSON.parse(source)
      if (!files || typeof files !== "object" || Array.isArray(files))
        throw Error("Invalid template index")
      for (const [name, digest] of Object.entries(files)) {
        checkPath(name)
        if (typeof digest !== "string" || !/^[0-9a-f]{64}$/.test(digest))
          throw Error("Invalid file digest")
        const data = await store.getBytes(dir + digest)
        if (!data || sha256(data) !== digest) throw Error("Invalid template")
        const path = join(stage, name)
        await mkdir(dirname(path), { recursive: true })
        await writeFile(path, data, { flag: "wx" })
      }
    }
    const target = join(root, "templates")
    await rm(target, { recursive: true, force: true })
    await rename(stage, target)
    if (marker) await writeFile(marker, "ready", { flag: "wx" })
  } finally {
    await rm(stage, { recursive: true, force: true })
  }
}
