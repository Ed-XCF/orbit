import { test } from "node:test"
import assert from "node:assert/strict"
import { apiFor } from "../src/api.ts"

test("admin requests omit service credentials and scope permission changes to the topic and user", async (t) => {
  const calls: { url: string; init: RequestInit }[] = []
  t.mock.method(globalThis, "fetch", async (url: string, init: RequestInit) => {
    calls.push({ url, init })
    return new Response("[]")
  })
  const api = apiFor()
  await api.list()
  assert.equal(new Headers(calls[0].init.headers).has("Authorization"), false)
  await api.access("finance", "alex", false)
  assert.equal(calls[1].url, "/admin/access")
  assert.deepEqual(JSON.parse(String(calls[1].init.body)), {
    topic_id: "finance",
    user_id: "alex",
    enabled: false,
  })
  await api.stop("box1")
  assert.equal(calls[2].url, "/admin/sandboxes/box1/stop")
  assert.equal(calls[2].init.method, "POST")
})

test("memory versions use an exclusive cursor and stay scoped to their user", async (t) => {
  const paths: string[] = []
  t.mock.method(globalThis, "fetch", async (url: string) => {
    paths.push(url)
    return new Response("[]")
  })
  const api = apiFor()
  await api.versions("sales", "a&b", 54)
  await api.memory("sales", "a&b", 43)
  assert.deepEqual(paths, [
    "/admin/memory/versions?topicId=sales&userId=a%26b&before=54",
    "/admin/memory?topicId=sales&userId=a%26b&version=43",
  ])
})
