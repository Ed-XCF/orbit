// Anonymous smart HTTPS remote inside a disposable test sandbox.
import { spawnSync } from "node:child_process"

Bun.serve({
  hostname: "127.0.0.1",
  port: 8443,
  tls: { key: Bun.file("key.pem"), cert: Bun.file("cert.pem") },
  async fetch(req) {
    const url = new URL(req.url)
    const input = Buffer.from(await req.arrayBuffer())
    const result = spawnSync("git", ["http-backend"], {
      env: {
        PATH: process.env.PATH,
        GIT_PROJECT_ROOT: process.cwd(),
        GIT_HTTP_EXPORT_ALL: "1",
        PATH_INFO: url.pathname,
        QUERY_STRING: url.search.slice(1),
        REQUEST_METHOD: req.method,
        CONTENT_TYPE: req.headers.get("Content-Type") || "",
        CONTENT_LENGTH: String(input.length),
      },
      input,
      maxBuffer: 32 * 1024 * 1024,
    })
    const boundary = result.stdout.indexOf("\r\n\r\n")
    if (boundary < 0) return new Response(null, { status: 500 })
    const headers = new Headers()
    for (const line of result.stdout.subarray(0, boundary).toString().split("\r\n")) {
      const colon = line.indexOf(":")
      headers.set(line.slice(0, colon), line.slice(colon + 1).trim())
    }
    return new Response(result.stdout.subarray(boundary + 4), { headers })
  },
})
