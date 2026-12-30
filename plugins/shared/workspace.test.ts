import { test, expect } from "bun:test"
import { mkdtemp, readFile, rm, writeFile, mkdir } from "node:fs/promises"
import { tmpdir } from "node:os"
import { initializeTemplates } from "./workspace.ts"

test("fresh templates replace only the template tree after all digests match", async () => {
  const root = await mkdtemp(tmpdir() + "/orbit-template-")
  try {
    await mkdir(root + "/templates")
    await writeFile(root + "/templates/old", "old")
    await writeFile(root + "/work", "persistent")
    const bytes = new Uint8Array([0, 255])
    const hash = new Bun.CryptoHasher("sha256").update(bytes).digest("hex")
    const manifest = (data: object) => ({
      template_kind: "index" as const,
      template_sha256: new Bun.CryptoHasher("sha256").update(JSON.stringify(data)).digest("hex"),
      skills_sha256: "a".repeat(64),
    })
    let index = { "dir/测试.xlsx": "0".repeat(64) }
    const store = {
      async get(k: string) {
        if (k.includes("index-")) return JSON.stringify(index)
      },
      async getBytes() {
        return bytes
      },
    }
    await expect(initializeTemplates(root, "prefix/", "x", store, manifest(index))).rejects.toThrow()
    expect(await readFile(root + "/templates/old", "utf8")).toBe("old")
    index = { "dir/测试.xlsx": hash }
    await initializeTemplates(root, "prefix/", "x", store, manifest(index))
    expect([...(await readFile(root + "/templates/dir/测试.xlsx"))]).toEqual([0, 255])
    expect(await readFile(root + "/work", "utf8")).toBe("persistent")
    expect(await Bun.file(root + "/templates/old").exists()).toBe(false)
    await expect(
      initializeTemplates(
        root,
        "prefix/",
        "x",
        {
          ...store,
          async get(k) {
            if (k.includes("index-")) return JSON.stringify({ "../work": hash })
          },
        },
        manifest({ "../work": hash }),
      ),
    ).rejects.toThrow()
  } finally {
    await rm(root, { recursive: true, force: true })
  }
})

test("a DSH restart in the same sandbox keeps changes under templates", async () => {
  const root = await mkdtemp(tmpdir() + "/orbit-restart-")
  try {
    const store = {
      async get() {
        return undefined
      },
      async getBytes() {
        return undefined
      },
    }
    const marker = root + "/.state"
    await initializeTemplates(root, "prefix/", null, store, null, marker)
    await writeFile(root + "/templates/user", "value")
    await initializeTemplates(root, "prefix/", null, store, null, marker)
    expect(await readFile(root + "/templates/user", "utf8")).toBe("value")
  } finally {
    await rm(root, { recursive: true, force: true })
  }
})

test("missing or modified template metadata keeps the previous workspace intact", async () => {
  const root = await mkdtemp(tmpdir() + "/orbit-missing-")
  try {
    await mkdir(root + "/templates")
    await writeFile(root + "/templates/old", "preserve")
    for (const template_kind of ["index", "git"] as const) {
      for (const value of [undefined, "{}"]) {
        const store = {
          async get() {
            return value
          },
          async getBytes() {
            return undefined
          },
        }
        await expect(
          initializeTemplates(root, "prefix/", "x", store, {
            template_kind,
            template_sha256: "0".repeat(64),
            skills_sha256: "a".repeat(64),
          }),
        ).rejects.toThrow()
        expect(await readFile(root + "/templates/old", "utf8")).toBe("preserve")
      }
    }
  } finally {
    await rm(root, { recursive: true, force: true })
  }
})
