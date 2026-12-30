// The ACP fixture runs against the host checkout. Keep its asynchronous callbacks
// compatible with the plugin, which also accepts synchronous delivery receipts.
import type { lifecycle } from "../../../sandbox/bridge/tests/lifecycle.ts"
import type { tasks } from "../src/task.ts"

type Production = ReturnType<ReturnType<typeof tasks>["lifecycle"]>
type Fixture = ReturnType<typeof lifecycle>
type Callback<T extends (...args: never[]) => unknown> = [
  Parameters<T>,
  Awaited<ReturnType<T>>,
]
type Equal<A, B> = [A, B] extends [B, A] ? true : false
type Assert<T extends true> = T

type Refusal = Assert<
  Equal<
    Callback<NonNullable<Parameters<Production["begin"]>[3]>>,
    Callback<Parameters<Fixture["begin"]>[3]>
  >
>
type Answer = Assert<
  Equal<Callback<Parameters<Production["finish"]>[2]>, Callback<Parameters<Fixture["finish"]>[2]>>
>
