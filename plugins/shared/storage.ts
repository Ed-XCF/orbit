import { S3Client } from "bun"
import type { Store } from "./types.ts"
import { required } from "./config.ts"

// Only the platform's storage identity is used. AGS renewal credentials never enter DSH.
export function storage(env: Record<string, string | undefined>) {
  const s3 = new S3Client({
    bucket: required(env, "S3_BUCKET"),
    endpoint: env.S3_ENDPOINT,
    region: env.S3_REGION,
    accessKeyId: required(env, "S3_ACCESS_KEY_ID"),
    secretAccessKey: required(env, "S3_SECRET_ACCESS_KEY"),
    sessionToken: env.S3_SESSION_TOKEN,
  })
  async function request(key: string, method: "GET" | "PUT", body?: string, once = false) {
    const url = s3.presign(key, { method, expiresIn: 60 })
    const response = await fetch(url, {
      method,
      body,
      redirect: "error",
      signal: AbortSignal.timeout(5000),
      headers: once ? { "If-None-Match": "*" } : {},
    })
    if (method === "GET" && response.status === 404) return undefined
    if (!response.ok) throw Error("Storage " + method + " failed: " + response.status)
    return response
  }
  return {
    async get(key) {
      return (await request(key, "GET"))?.text()
    },
    async getBytes(key: string) {
      return (await request(key, "GET"))?.bytes()
    },
    async put(key, value, once) {
      await (await request(key, "PUT", value, once))?.body?.cancel()
    },
    async *keys(prefix) {
      let continuationToken: string | undefined
      do {
        const page = await s3.list({ prefix, continuationToken })
        for (const entry of page.contents ?? []) yield entry.key
        continuationToken = page.nextContinuationToken
      } while (continuationToken)
    },
  } satisfies Store & { getBytes(key: string): Promise<Uint8Array | undefined> }
}
