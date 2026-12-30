// Enterprise services use HTTPS. Plain HTTP is restricted to loopback fixtures.
export function serviceEndpoint(value: string): string {
  const url = new URL(value)
  const secure = url.protocol === "https:" || (url.protocol === "http:" && url.hostname === "127.0.0.1")
  if (!secure || url.username || url.password || url.search || url.hash)
    throw Error("Invalid service URL")
  return value
}
