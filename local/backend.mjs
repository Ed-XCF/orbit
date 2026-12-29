// Local preview only. Switch new requests after readiness, drain existing SSE on the old JVM.
import { spawn } from "node:child_process";
import { once } from "node:events";
import { copyFileSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { createServer, request } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { setTimeout as delay } from "node:timers/promises";

const host = "127.0.0.1";
const children = new Set();
let active,
  updating = false,
  closing = false;
const server = createServer((req, res) => {
  const target = active;
  if (!target || target.exited) return res.writeHead(503).end();
  target.requests++;
  const upstream = request(
    {
      host,
      port: target.port,
      method: req.method,
      path: req.url,
      headers: { ...req.headers, connection: "close" },
      agent: false,
    },
    (reply) => {
      res.writeHead(reply.statusCode, reply.headers);
      reply.on("error", () => res.destroy());
      reply.pipe(res);
    },
  );
  res.once("close", () => {
    upstream.destroy();
    target.requests--;
    if (target !== active && !target.requests) target.child.kill();
  });
  upstream.on("error", () => {
    if (!res.headersSent) res.writeHead(502).end();
    else res.destroy();
  });
  req.pipe(upstream);
});

async function deploy() {
  if (updating || closing || children.size > 1) return;
  updating = true;
  const port = active?.port === 18084 ? 18085 : 18084;
  const dir = mkdtempSync(join(tmpdir(), "orbit-backend-"));
  const jar = join(dir, "orbit.jar");
  let child;
  try {
    copyFileSync("backend/target/orbit-0.0.1-SNAPSHOT.jar", jar);
    child = spawn("java", ["-XX:TieredStopAtLevel=1", "-jar", jar], {
      stdio: "inherit",
      env: { ...process.env, SERVER_PORT: String(port) },
    });
    const candidate = { port, child, requests: 0, exited: false };
    children.add(child);
    child.once("close", () => {
      candidate.exited = true;
      children.delete(child);
      rmSync(dir, { recursive: true, force: true });
      if (!closing && candidate === active) void deploy();
    });
    child.on("error", (error) => console.error(error.message));
    for (let i = 0; i < 150 && !candidate.exited && !closing; i++) {
      await delay(200);
      try {
        const health = await fetch(
          "http://" + host + ":" + port + "/actuator/health/readiness",
          { signal: AbortSignal.timeout(1000) },
        );
        if (
          health.ok &&
          (await health.json()).status === "UP" &&
          !candidate.exited &&
          !closing
        ) {
          const previous = active;
          active = candidate;
          console.info(
            "Orbit ready",
            port,
            "draining",
            previous?.requests ?? 0,
          );
          if (previous && !previous.requests) previous.child.kill();
          return;
        }
      } catch {
        /* JVM is still starting. */
      }
    }
    throw Error("Backend did not become ready");
  } catch (error) {
    console.error(error.message);
    if (child) child.kill();
    else rmSync(dir, { recursive: true, force: true });
    if (!active || active.exited) server.close();
  } finally {
    updating = false;
  }
}

function stop() {
  closing = true;
  server.close();
  for (const child of children) child.kill();
}
process.on("SIGTERM", stop);
process.on("SIGINT", stop);
process.on("SIGHUP", deploy);
server.listen(Number(process.env.SERVER_PORT), host);
await once(server, "listening");
const pidFile = join(process.env.ORBIT_PREVIEW_ROOT, "backend.pid");
writeFileSync(pidFile, String(process.pid), { mode: 0o600 });
process.on("exit", () => rmSync(pidFile, { force: true }));
await deploy();
