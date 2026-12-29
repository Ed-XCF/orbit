// The agent listens on container loopback. Expose only its two authenticated
// HTTP routes to Edvabe inside the private Docker network.
Bun.serve({
  hostname: "0.0.0.0",
  port: 8080,
  idleTimeout: 150,
  async fetch(request) {
    const path = new URL(request.url).pathname
    if (path !== "/v1/models" && path !== "/v1/chat/completions") {
      return new Response(null, { status: 404 })
    }
    try {
      return await fetch(new Request("http://127.0.0.1:8787" + path, request))
    } catch {
      return new Response(null, { status: 503 })
    }
  },
})
