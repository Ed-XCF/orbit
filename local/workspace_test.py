import unittest

from execution import Execution


class WorkspaceTest(unittest.TestCase):
    def test_text_reply_does_not_create_files(self):
        engine = Execution({"execution": {"file_access": "READ_WRITE"}, "servers": []})
        files = {}
        engine.authorize("核对发票")
        engine.update_files(files, "核对发票", "ok")
        self.assertEqual(files, {})

    def test_worktree_write_stays_local(self):
        engine = Execution({"execution": {"file_access": "READ_WRITE"}, "servers": []})
        files = {}
        command = "写入文件 worktree/artifacts/report.txt"
        engine.authorize(command)
        engine.update_files(files, command, "ok")
        self.assertIn("worktree/artifacts/report.txt", files)
