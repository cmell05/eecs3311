package com.planpilot.eval;

import com.planpilot.ai.LLMClientException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static com.planpilot.eval.EvalTestSupport.*;

class EvalWorkflowGuidanceTest {
    @TempDir Path directory;

    @Test void missingClarificationQuestionIsRepairedUsingOriginalRequest() {
        var prompts = new ArrayList<String>();
        var replies = new ArrayDeque<>(List.of(command("clarify", "{}"),
                command("clarify", "{\"question\":\"What deadline date and time should I use?\"}")));
        try (var session = session(directory, (s, p) -> { prompts.add(p); return replies.remove(); });
             var trace = new EvalTrace(new Exporter(), List.of())) {
            assertEquals("What deadline date and time should I use?", session.answer("Add a general reading task", trace));
            assertTrue(prompts.get(1).contains("Add a general reading task"));
            assertTrue(prompts.get(1).contains("Missing question"));
            assertTrue(session.controller().getTasks().isEmpty());
        }
    }

    @Test void incompleteAvailabilityIsRepairedBeforeAnyPreparationAndStillNeedsConfirmation() {
        var replies = new ArrayDeque<>(List.of(command("add_availability", "{\"end\":\"2026-12-04T12:00\",\"status\":\"AVAILABLE\"}"),
                command("add_availability", "{\"start\":\"2026-12-04T09:00\",\"end\":\"2026-12-04T12:00\",\"type\":\"AVAILABLE\"}")));
        var exporter = new Exporter();
        try (var session = session(directory, (s, p) -> replies.remove()); var trace = new EvalTrace(exporter, List.of())) {
            assertTrue(session.answer("Available tomorrow 09:00 to 12:00", trace).contains("Proposed add_availability"));
            assertTrue(session.controller().getAvailability(java.time.LocalDateTime.MIN, java.time.LocalDateTime.MAX).isEmpty());
            session.answer("confirm", trace);
            assertEquals(1, session.controller().getAvailability(java.time.LocalDateTime.MIN, java.time.LocalDateTime.MAX).size());
            assertEquals(2, exporter.spans.stream().filter(s -> s.getName().startsWith("chat ")).count());
            assertEquals(1, exporter.spans.stream().filter(s -> s.getName().equals("prepare_add_availability")).count());
        }
    }

    @Test void failedRepairIsBoundedAndCannotSaveOrConfirmAnything() {
        var calls = new AtomicInteger();
        try (var session = session(directory, (s, p) -> { calls.incrementAndGet(); return command("generate_schedule", "{}"); });
             var trace = new EvalTrace(new Exporter(), List.of())) {
            String answer = session.answer("Generate a schedule", trace);
            assertTrue(answer.contains("planning start and end dates"));
            assertFalse(answer.contains("Provide startDate."));
            assertEquals(2, calls.get());
            assertTrue(session.answer("confirm", trace).contains("no pending action"));
            assertTrue(session.controller().getCurrentSchedule().isEmpty());
        }
    }

    @Test void repairedPlanningWindowGeneratesOnlyAfterConfirmationThroughRealPlanner() {
        var replies = new ArrayDeque<>(List.of(command("generate_schedule", "{\"endDate\":\"2026-12-05\"}"),
                command("generate_schedule", "{\"startDate\":\"2026-12-04\",\"endDate\":\"2026-12-05\"}")));
        try (var session = session(directory, (s, p) -> replies.remove()); var trace = new EvalTrace(new Exporter(), List.of())) {
            var c = session.controller();
            c.addTask(new com.planpilot.domain.GeneralTask("Read", java.time.LocalDateTime.of(2026,12,5,17,0),
                    2, 2, com.planpilot.domain.PriorityLevel.MEDIUM));
            c.addAvailability(new com.planpilot.domain.AvailabilityBlock(java.time.LocalDateTime.of(2026,12,4,9,0),
                    java.time.LocalDateTime.of(2026,12,4,12,0), com.planpilot.domain.AvailabilityType.AVAILABLE));
            assertTrue(session.answer("Generate a plan for December 4 through 5", trace).contains("Proposed generate_schedule"));
            assertTrue(c.getCurrentSchedule().isEmpty());
            session.answer("confirm", trace);
            assertEquals(2, c.getCurrentSchedule().orElseThrow().getStudyBlocks().size());
        }
    }

    @Test void repairCannotSwitchToAnotherMutationAndNetworkFailureIsNotFabricated() {
        var replies = new ArrayDeque<>(List.of(command("add_availability", "{}"), command("delete_course", "{\"course\":\"MATH201\"}")));
        try (var session = session(directory, (s, p) -> replies.remove()); var trace = new EvalTrace(new Exporter(), List.of())) {
            assertThrows(LLMClientException.class, () -> session.answer("Add available time", trace));
            assertTrue(session.controller().getCourses().isEmpty());
        }
        var calls = new AtomicInteger();
        try (var session = session(directory.resolve("network"), (s, p) -> {
            if (calls.incrementAndGet() == 1) return command("clarify", "{}");
            throw new LLMClientException("Provider unavailable");
        }); var trace = new EvalTrace(new Exporter(), List.of())) {
            assertThrows(LLMClientException.class, () -> session.answer("Add a task", trace));
            assertEquals(2, calls.get());
        }
    }

    @Test void stateIncludesGroundedCompletionSummaryWithoutInventingFeasibility() {
        try (var session = session(directory, (s, p) -> command("state", "{}")); var trace = new EvalTrace(new Exporter(), List.of())) {
            var empty = node(session.answer("What was completed and is the plan feasible?", trace));
            assertTrue(empty.path("summary").asText().contains("feasibility has not been assessed"));
            assertTrue(empty.path("summary").asText().contains("0 tasks"));
            session.controller().addTask(new com.planpilot.domain.GeneralTask("Read", java.time.LocalDateTime.of(2026,12,5,17,0),
                    2, 2, com.planpilot.domain.PriorityLevel.MEDIUM));
            var saved = node(session.answer("Summarize the saved workload", trace));
            assertEquals(1, saved.path("tasks").size());
            assertTrue(saved.path("summary").asText().contains("remaining task effort: 2.00 hours"));
            assertFalse(saved.has("schedule"));
        }
    }

    @Test void missingScheduleOrRecoveryPrerequisitesExplainNextStepsWithoutAdviceCalls() {
        for (String op : List.of("recovery_advice", "recover", "record_progress", "explain_schedule", "recommend_replan")) {
            String args = switch (op) {
                case "recover" -> "{\"action\":\"KEEP_CURRENT_CONSTRAINTS\"}";
                case "record_progress" -> "{\"session\":\"nonexistent\",\"status\":\"PARTIAL\",\"hours\":1}";
                case "explain_schedule" -> "{\"question\":\"Why?\"}";
                default -> "{}";
            };
            var calls = new AtomicInteger();
            try (var session = session(directory.resolve(op), (s, p) -> { calls.incrementAndGet(); return command(op, args); });
                 var trace = new EvalTrace(new Exporter(), List.of())) {
                String answer = session.answer("Perform the requested action", trace);
                assertTrue(answer.contains("confirm schedule generation"), answer);
                assertEquals(1, calls.get(), "Missing prerequisites must not call AI advice");
                assertTrue(session.controller().getCurrentSchedule().isEmpty());
            }
        }
    }

    @Test void summariesDistinguishRecordedDeficitFromOutdatedScheduleAndDoNotInventSoftScores() {
        var tools = registry(directory);
        tools.apply(tools.prepare("add_task", node("{\"title\":\"Read\",\"deadline\":\"2026-12-05T17:00\",\"estimatedHours\":2,"
                + "\"difficulty\":2,\"importance\":\"MEDIUM\",\"kind\":\"GENERAL\"}")));
        tools.apply(tools.prepare("generate_schedule", node("{\"startDate\":\"2026-12-04\",\"endDate\":\"2026-12-05\"}")));
        String deficit = tools.query("state", node("{}")).path("summary").asText();
        assertTrue(deficit.contains("2.00 hours were reported unscheduled"));
        assertTrue(deficit.contains("No separate soft-preference score"));
        tools.apply(tools.prepare("add_availability", node("{\"start\":\"2026-12-04T09:00\",\"end\":\"2026-12-04T13:00\",\"type\":\"AVAILABLE\"}")));
        tools.apply(tools.prepare("generate_schedule", node("{\"startDate\":\"2026-12-04\",\"endDate\":\"2026-12-05\"}")));
        tools.apply(tools.prepare("update_task", node("{\"task\":\"Read\",\"estimatedHours\":3}")));
        assertTrue(tools.query("state", node("{}")).path("summary").asText().contains("schedule is outdated"));
    }

    @Test void sentenceConfirmationClarifiesInsteadOfCreatingOrApplyingRecovery() {
        try (var session = session(directory, (s, p) -> command("add_course", "{\"code\":\"MATH201\",\"name\":\"Math\"}"));
             var trace = new EvalTrace(new Exporter(), List.of())) {
            assertTrue(session.answer("Confirm the proposed recovery action", trace).contains("no pending action"));
            session.answer("Create a course", trace);
            assertTrue(session.answer("Confirm the course and delete tasks", trace).contains("reply exactly confirm"));
            assertTrue(session.controller().getCourses().isEmpty());
            session.answer("confirm", trace);
            assertEquals(1, session.controller().getCourses().size());
        }
    }
}
