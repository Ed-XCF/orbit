import json
import unittest
import uuid

import native_session as native


class NativeTest(unittest.TestCase):
    def test_resume_requires_exact_terminal_id_and_done(self):
        current = str(uuid.uuid4())
        state = {"sessionId": current}

        def finish(value):
            return (
                b"data: "
                + json.dumps(
                    {
                        "sessionId": value,
                        "choices": [{"delta": {}, "finish_reason": "stop"}],
                    }
                ).encode()
            )

        done = b"data: [DONE]"
        for frames in (
            [done],
            [finish(current)],
            [finish(None), done],
            [finish(str(uuid.uuid4())), done],
        ):
            with self.assertRaises(ValueError):
                list(native.completion(frames, state))
            self.assertEqual(state["sessionId"], current)
        fresh = {}
        list(native.completion([finish(current), done], fresh))
        self.assertEqual(fresh, state)

    def test_missing_native_files_do_not_start_a_new_session(self):
        state = {"sessionId": str(uuid.uuid4())}
        with self.assertRaises(ValueError):
            native.resume_state({"history/orbit.json": json.dumps(state)})
        with self.assertRaises(ValueError):
            native.resume_state(
                {"history/orbit.json": "{}", "history/native/wrong.jsonl": "x"}
            )

    def test_only_new_messages_and_tool_result_use_native_id(self):
        state = {}
        first = native.request_body("model", state, "查 A1001", "客服", "可查订单")
        self.assertNotIn("sessionId", first)
        self.assertEqual(first["messages"][-1], {"role": "user", "content": "查 A1001"})
        state["sessionId"] = str(uuid.uuid4())
        result = native.request_body("model", state, None, "", "已发货")
        self.assertEqual(result["sessionId"], state["sessionId"])
        self.assertEqual(result["messages"], [{"role": "system", "content": "已发货"}])
        followup = native.request_body("model", state, "能退款吗", "客服", "")
        self.assertEqual(
            followup["messages"], [{"role": "user", "content": "能退款吗"}]
        )
        changed = native.request_body("model", state, "下一轮", "新偏好", "")
        self.assertEqual(changed["messages"][0]["content"], "新偏好")
