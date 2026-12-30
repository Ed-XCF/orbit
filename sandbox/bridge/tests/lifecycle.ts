type Delivery = "SENT" | "CANCELLED" | "UNKNOWN"
export const calls: string[] = []
export const state = {
  model: "mock",
  sessionId: "shared-id",
  buffered: true,
  messageId: "",
  async begin(
    id: string,
    input: string,
    messageId: string,
    refuse: (text: string) => Promise<Delivery>
  ): Promise<string | undefined> {
    state.messageId = messageId
    if (id === "blocked") {
      state.refusalSent = await refuse("Input refused")
      return "Input refused"
    }
    calls.push(`begin:${id}:${input}`)
    if (id === "unavailable") throw Error("storage unavailable")
  },
  refusalSent: undefined as Delivery | undefined,
  streamed: "",
  delivery: undefined as Delivery | undefined,
  async finish(
    status: string,
    output: string,
    deliver: (text: string) => Promise<Delivery>,
    streamed: string
  ) {
    state.streamed = streamed
    calls.push(`finish:${status}:${output}`)
    const result =
      status === "BLOCKED" || (state.buffered && output.includes("secret"))
        ? { blocked: true, text: "blocked" }
        : { blocked: false, text: output }
    if (status === "COMPLETED" || status === "BLOCKED") state.delivery = await deliver(result.text)
    return result
  },
  async history() {
    return [{ role: "assistant", text: "blocked", id: "one" }]
  },
  native: undefined as string | undefined,
  async saveNative(value: string) {
    state.native = value
  },
  async readNative() {
    return process.env.TEST_ARCHIVE ?? state.native
  }
}
export function lifecycle() {
  return state
}
