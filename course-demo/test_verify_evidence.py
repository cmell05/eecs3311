"""Synthetic unit fixtures for the evidence checker, never official or live evidence."""
import contextlib
import io
import json
import tempfile
import unittest
from pathlib import Path

from verify_evidence import verify


class EvidenceCheckerTest(unittest.TestCase):
    def fixture(self, root):
        task = dict(id="task-1", title="Design report for EECS3311", deadline="2026-12-05T17:00",
                    estimatedHours=2, kind="ACADEMIC", course="EECS3311", difficulty=3,
                    importance="MEDIUM", assessmentWeight=20, academicType="ASSIGNMENT")
        state = dict(courses=[dict(code="EECS3311", name="Software Design")], tasks=[task],
                     schedule=dict(status="CURRENT", start="2026-12-04", end="2026-12-05"),
                     preferences=dict(maxSessionMinutes=60, breakMinutes=10),
                     availability=[dict(type="AVAILABLE", start="2026-12-04T09:00", end="2026-12-04T13:00")],
                     sessions=[dict(taskId="task-1", start="2026-12-04T09:00", end="2026-12-04T10:00", durationHours=1),
                               dict(taskId="task-1", start="2026-12-04T10:10", end="2026-12-04T11:10", durationHours=1)])
        spans = [dict(model_content=dict(input=dict(status="present"), output=dict(status="present")))]
        for name in ["add_course", "parse_task", "add_task", "add_availability", "generate_schedule"]:
            spans.append(dict(name=name, attributes={"gen_ai.tool.name": name},
                              tool_content_status=dict(arguments="present", result="present")))
        submissions = root / "submissions"
        submissions.mkdir()
        for i in range(10):
            output = json.dumps(dict(status="applied", state=state)) if i == 3 else json.dumps(state) if i == 8 else "test fixture"
            item = dict(output=output, extensions=dict(trace_evidence=dict(spans=spans if i == 0 else [],
                                                                          reasons=["trace_attribute_not_allowlisted"] if i == 0 else [])))
            (submissions / f"step-{i:04}.json").write_text(json.dumps(item), encoding="utf-8")
        return submissions

    def change(self, path, update):
        item = json.loads(path.read_text())
        state = json.loads(item["output"])
        update(state)
        item["output"] = json.dumps(state)
        path.write_text(json.dumps(item))

    def test_accepted_title_variation_is_reported_without_claiming_data_loss(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            self.fixture(root)
            output = io.StringIO()
            with contextlib.redirect_stdout(output):
                verify(root)
            self.assertIn("Wording note", output.getvalue())
            self.assertIn("trace_attribute_not_allowlisted", output.getvalue())

    def test_changed_identity_is_still_rejected(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            files = self.fixture(root)
            self.change(files / "step-0008.json", lambda s: s["tasks"][0].update(id="different-task"))
            with self.assertRaisesRegex(ValueError, "identity did not persist"):
                verify(root)

    def test_wrong_required_fields_are_rejected_even_if_accepted(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            files = self.fixture(root)
            self.change(files / "step-0003.json", lambda s: s["state"]["tasks"][0].update(estimatedHours=3))
            self.change(files / "step-0008.json", lambda s: s["tasks"][0].update(estimatedHours=3))
            with self.assertRaisesRegex(ValueError, "required academic fields"):
                verify(root)

    def test_wrong_session_reference_is_rejected(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            files = self.fixture(root)
            self.change(files / "step-0008.json", lambda s: s["sessions"][0].update(taskId="different-task"))
            with self.assertRaisesRegex(ValueError, "sessions do not reference"):
                verify(root)

    def test_invalid_timing_and_missing_model_content_are_rejected(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            files = self.fixture(root)
            self.change(files / "step-0008.json", lambda s: s["sessions"][1].update(start="2026-12-04T09:30", end="2026-12-04T10:30"))
            with self.assertRaisesRegex(ValueError, "overlap|break"):
                verify(root)
            path = files / "step-0000.json"
            item = json.loads(path.read_text())
            item["extensions"]["trace_evidence"]["spans"][0]["model_content"]["output"]["status"] = "missing"
            path.write_text(json.dumps(item))
            with self.assertRaisesRegex(ValueError, "missing request/response"):
                verify(root)


if __name__ == "__main__":
    unittest.main()
