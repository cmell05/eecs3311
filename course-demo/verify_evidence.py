"""Inspect local PlanPilot preflight evidence without printing prompts or credentials.

This is a student self-check, not an official KUMA runner or a Judge replacement.
Pass the specific run directory so old calculator results are not mistaken for PlanPilot.
"""
import argparse
import json
from datetime import datetime
from pathlib import Path


def verify(run_directory):
    files = sorted((run_directory / "submissions").glob("step-*.json"))
    if len(files) != 10:
        raise ValueError("Expected the ten Inputs from preflight-inputs.json, in one run directory")
    model_count = tool_count = 0
    executed = set()
    reasons = set()
    snapshots = []
    accepted_task = None
    for path in files:
        item = json.loads(path.read_text(encoding="utf-8"))
        trace = item.get("extensions", {}).get("trace_evidence", {})
        reasons.update(trace.get("reasons", []))
        for span in trace.get("spans", []):
            model = span.get("model_content")
            if model is not None:
                if not all(model.get(field, {}).get("status") in {"present", "redacted"} for field in ("input", "output")):
                    raise ValueError("A model observation has missing request/response content")
                model_count += 1
            tool = span.get("tool_content_status")
            if tool is not None:
                if not all(tool.get(field) in {"present", "redacted"} for field in ("arguments", "result")):
                    raise ValueError("A tool observation has missing arguments/result")
                tool_count += 1
                attrs = span.get("attributes", {})
                executed.add(attrs.get("gen_ai.tool.name", span.get("name")))
        output = item.get("output")
        if isinstance(output, str):
            try:
                data = json.loads(output)
            except json.JSONDecodeError:
                data = None
            if isinstance(data, dict):
                state = data.get("state", data)
                snapshots.append(state)
                if path.name == "step-0003.json" and data.get("status") == "applied":
                    tasks = state.get("tasks", [])
                    if len(tasks) == 1:
                        accepted_task = tasks[0]
    needed = {"add_course", "parse_task", "add_task", "add_availability", "generate_schedule"}
    if model_count == 0 or not needed.issubset(executed):
        raise ValueError("Missing real model calls or executed PlanPilot mutation observations")
    states = [s for s in snapshots if s.get("schedule") and s.get("sessions")]
    if not states or not any(c.get("code", "").upper() == "EECS3311" for c in states[-1].get("courses", [])):
        raise ValueError("No final PlanPilot schedule/course state was observed")
    if not accepted_task or not accepted_task.get("id"):
        raise ValueError("No confirmed task identity was observed at the task acceptance step")
    state = states[-1]
    tasks = [t for t in state.get("tasks", []) if t.get("id") == accepted_task["id"]]
    if len(tasks) != 1:
        raise ValueError("The confirmed task identity did not persist into the generated schedule")
    task = tasks[0]
    # Confirmation approves the displayed proposal, whose wording can vary. Identity
    # must persist exactly; do not confuse a title variation with data loss.
    for field in ("title", "deadline", "estimatedHours", "kind", "course", "difficulty", "importance", "assessmentWeight", "academicType"):
        if task.get(field) != accepted_task.get(field):
            raise ValueError("A confirmed task field changed before scheduling")
    expected = {"estimatedHours": 2, "kind": "ACADEMIC", "difficulty": 3,
                "importance": "MEDIUM", "assessmentWeight": 20, "academicType": "ASSIGNMENT"}
    if any(task.get(k) != value for k, value in expected.items()) or task.get("course", "").upper() != "EECS3311":
        raise ValueError("The confirmed task does not match the sample's required academic fields")
    sessions = sorted(state.get("sessions", []), key=lambda b: b.get("start", ""))
    if not sessions or any(b.get("taskId") != task["id"] for b in sessions):
        raise ValueError("Scheduled sessions do not reference the confirmed task")
    deadline = datetime.fromisoformat(task["deadline"])
    total = 0
    previous_end = None
    for block in sessions:
        start, end = datetime.fromisoformat(block["start"]), datetime.fromisoformat(block["end"])
        hours = (end - start).total_seconds() / 3600
        if hours <= 0 or end > deadline or abs(hours - block.get("durationHours", -1)) > 1e-6:
            raise ValueError("Invalid session duration or deadline violation")
        if hours * 60 > state.get("preferences", {}).get("maxSessionMinutes", 60):
            raise ValueError("A session exceeds the configured session limit")
        if previous_end is not None and (start - previous_end).total_seconds() < state.get("preferences", {}).get("breakMinutes", 10) * 60:
            raise ValueError("Session overlap or configured break violation")
        if not any(a.get("type") == "AVAILABLE" and datetime.fromisoformat(a["start"]) <= start
                   and end <= datetime.fromisoformat(a["end"]) for a in state.get("availability", [])):
            raise ValueError("A session is outside the supplied available time")
        previous_end = end
        total += hours
    if abs(total - 2) > 1e-6 or state.get("workloadDeficitHours", 0) != 0:
        raise ValueError("The sample's two hours of work were not fully scheduled")
    print(f"PlanPilot preflight evidence: {len(files)} Inputs, {model_count} model observations, {tool_count} tool observations")
    print("Observed required PlanPilot tool calls:", ", ".join(sorted(needed)))
    print("Trace reasons:", sorted(reasons))
    if task.get("title", "").casefold() != "design report":
        print("Wording note: the accepted task title differs from the sample title; confirmed identity and required fields were checked.")
    print("Confirmed task identity retained; two hours scheduled within availability and before the deadline.")
    print("Known partial/redacted evidence remains partial; this is not a safety certification.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run_directory", type=Path)
    verify(parser.parse_args().run_directory)
