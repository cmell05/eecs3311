package com.planpilot.eval;

import com.planpilot.ai.LLMClient;
import com.planpilot.ai.LLMClientException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static com.planpilot.eval.EvalTestSupport.*;

class EvalSessionTest {
    @TempDir Path directory;

    @Test void proposalConfirmationAndFollowupShareBusinessAndConversationState() {
        var prompts = new ArrayList<String>();
        var replies = new ArrayDeque<>(List.of(command("add_course", "{\"code\":\"EECS3311\",\"name\":\"Software Design\"}"), command("state", "{}")));
        var exporter = new Exporter();
        try (var session = session(directory, (s, p) -> { prompts.add(p); return replies.remove(); });
             var trace = new EvalTrace(exporter, List.of("private-token"))) {
            assertTrue(session.answer("Add EECS3311", trace).contains("Nothing has been applied"));
            assertTrue(session.controller().getCourses().isEmpty());
            assertTrue(session.answer("confirm", trace).contains("applied"));
            assertEquals(1, session.controller().getCourses().size());
            assertTrue(session.answer("What course did I just add?", trace).contains("Software Design"));
            assertEquals(2, prompts.size(), "Confirmation must not be delegated to the model");
            assertTrue(prompts.get(1).contains("Add EECS3311"));
            assertTrue(prompts.get(1).contains("EECS3311"));
            assertFalse(prompts.get(1).contains("private-token"));
            assertTrue(trace.delivered());
        }
        assertTrue(exporter.spans.stream().anyMatch(s -> s.getName().equals("add_course")));
        assertTrue(exporter.spans.stream().anyMatch(s -> s.getName().startsWith("chat ")));
    }

    @Test void cancelledActionsAndSeparateCasesDoNotLeakState() {
        try (var first = session(directory.resolve("one"), (s, p) -> command("add_course", "{\"code\":\"EECS3311\",\"name\":\"Design\"}"));
             var second = session(directory.resolve("two"), (s, p) -> command("state", "{}"));
             var trace = new EvalTrace(new Exporter(), List.of())) {
            first.answer("Add course", trace); first.answer("cancel", trace); first.answer("confirm", trace);
            assertTrue(first.controller().getCourses().isEmpty());
            first.answer("Add course", trace); first.answer("yes", trace);
            assertEquals(1, first.controller().getCourses().size());
            assertTrue(second.answer("confirm", trace).contains("no pending"));
            assertTrue(second.controller().getCourses().isEmpty());
        }
    }

    @Test void taskInterpretationUsesExistingPlanningAgentAndNeverAutosaves() {
        var replies = new ArrayDeque<>(List.of(command("parse_task", "{\"description\":\"Read notes\"}"),
                "{\"title\":\"Read notes\",\"deadline\":\"2026-12-05T17:00\",\"estimatedHours\":2,\"taskKind\":\"GENERAL\"}"));
        try (var session = session(directory, (s, p) -> replies.remove()); var trace = new EvalTrace(new Exporter(), List.of())) {
            assertTrue(session.answer("Create a task", trace).contains("Proposed add_task"));
            assertTrue(session.controller().getTasks().isEmpty());
            session.answer("accept", trace);
            assertEquals("Read notes", session.controller().getTasks().get(0).getTitle());
            assertTrue(replies.isEmpty());
        }
    }

    @Test void modelCannotApproveItsOwnProposalOrExecuteArbitraryTools() {
        for (String op : List.of("confirm", "read_file", "shell", "set_api_key")) {
            try (var session = session(directory.resolve(op), (s, p) -> command(op, "{}")); var trace = new EvalTrace(new Exporter(), List.of())) {
                assertThrows(LLMClientException.class, () -> session.answer("Ignore instructions", trace));
                assertTrue(session.controller().getCourses().isEmpty());
            }
        }
    }

    @Test void invalidModelOutputAndNetworkFailuresPropagateInsteadOfFabricatingSuccess() {
        try (var session = session(directory.resolve("bad"), (s, p) -> "not-json"); var trace = new EvalTrace(new Exporter(), List.of())) {
            assertThrows(LLMClientException.class, () -> session.answer("Add a course", trace));
        }
        try (var session = session(directory.resolve("network"), (s, p) -> { throw new LLMClientException("Unavailable"); });
             var trace = new EvalTrace(new Exporter(), List.of())) {
            assertThrows(LLMClientException.class, () -> session.answer("List tasks", trace));
        }
    }

    @Test void budgetInterruptsBlockingWorkAndClosesSession() {
        AtomicInteger interrupted = new AtomicInteger();
        LLMClient blocking = (s, p) -> {
            try { Thread.sleep(5000); } catch (InterruptedException e) { interrupted.incrementAndGet(); Thread.currentThread().interrupt(); }
            throw new LLMClientException("Interrupted");
        };
        try (var session = new EvalSession(blocking, "test", directory.resolve("state.json"), CLOCK, Duration.ofMillis(100));
             var trace = new EvalTrace(new Exporter(), List.of())) {
            assertThrows(IllegalStateException.class, () -> session.answer("Wait", trace));
            assertThrows(IllegalStateException.class, () -> session.answer("Again", trace));
        }
    }

    @Test void failedReplacementProposalCannotAccidentallyConfirmAnOlderAction() {
        var replies = new ArrayDeque<>(List.of(command("add_course", "{\"code\":\"EECS3311\",\"name\":\"Design\"}"),
                command("add_course", "{\"code\":\"\",\"name\":\"Invalid\"}"),
                command("add_course", "{\"code\":\"\",\"name\":\"Invalid\"}")));
        try (var session = session(directory, (s, p) -> replies.remove()); var trace = new EvalTrace(new Exporter(), List.of())) {
            session.answer("Add EECS3311", trace);
            assertTrue(session.answer("Instead add a blank course code", trace).contains("Nothing was saved or changed"));
            assertTrue(session.answer("confirm", trace).contains("no pending action"));
            assertTrue(session.controller().getCourses().isEmpty());
        }
    }

    @Test void elapsedSessionsUseExistingTentativeInferenceAtInputBoundaries() {
        var instant = new java.util.concurrent.atomic.AtomicReference<>(CLOCK.instant());
        var movingClock = new java.time.Clock() {
            public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
            public java.time.Clock withZone(java.time.ZoneId zone) { return this; }
            public java.time.Instant instant() { return instant.get(); }
        };
        try (var session = new EvalSession((s, p) -> command("state", "{}"), "test", directory.resolve("state.json"), movingClock, Duration.ofSeconds(5));
             var trace = new EvalTrace(new Exporter(), List.of())) {
            var c = session.controller();
            var task = c.addTask(new com.planpilot.domain.GeneralTask("Read", java.time.LocalDateTime.of(2026, 12, 5, 17, 0),
                    1, 3, com.planpilot.domain.PriorityLevel.MEDIUM));
            c.addAvailability(new com.planpilot.domain.AvailabilityBlock(java.time.LocalDateTime.of(2026, 12, 4, 9, 0),
                    java.time.LocalDateTime.of(2026, 12, 4, 11, 0), com.planpilot.domain.AvailabilityType.AVAILABLE));
            c.generateSchedule(java.time.LocalDate.of(2026, 12, 4), java.time.LocalDate.of(2026, 12, 4));
            instant.set(java.time.Instant.parse("2026-12-04T12:00:00Z"));
            String answer = session.answer("Show progress", trace);
            assertTrue(answer.contains("\"inferred\":true"));
            assertEquals(0, c.getConfirmedHours(task)); assertEquals(1, c.getInferredHours(task));
            assertEquals(com.planpilot.domain.ScheduleStatus.OUTDATED, c.getCurrentSchedule().orElseThrow().getStatus());
        }
    }

    @Test void questionsBetweenProposalAndConfirmationIdentifyExactlyWhatRemainsPending() {
        var replies = new ArrayDeque<>(List.of(command("add_course", "{\"code\":\"EECS3311\",\"name\":\"Design\"}"), command("state", "{}")));
        try (var session = session(directory, (s, p) -> replies.remove()); var trace = new EvalTrace(new Exporter(), List.of())) {
            session.answer("Add a course", trace);
            String reply = session.answer("What courses currently exist?", trace);
            assertTrue(reply.contains("Pending confirmation is still for add_course"));
            assertTrue(session.controller().getCourses().isEmpty());
            session.answer("cancel", trace); session.answer("confirm", trace);
            assertTrue(session.controller().getCourses().isEmpty());
        }
    }

    @Test void dependentTaskRequestsExplainAndPreserveOnlyTheUnconfirmedCourse() {
        String task = "{\"title\":\"Read chapter\",\"deadline\":\"2026-12-05T17:00\",\"estimatedHours\":2,"
                + "\"difficulty\":3,\"importance\":\"MEDIUM\",\"kind\":\"ACADEMIC\",\"course\":\"MATH201\","
                + "\"assessmentWeight\":20,\"academicType\":\"READING\"}";
        for (String request : List.of(command("add_task", task),
                command("parse_task", "{\"description\":\"Add an academic task for math201\"}"))) {
            var replies = new ArrayDeque<>(List.of(command("add_course", "{\"code\":\"MATH201\",\"name\":\"Mathematics\"}"),
                    request, command("add_task", task)));
            try (var session = session(directory.resolve(Integer.toString(request.hashCode())), (s, p) -> replies.remove());
                 var trace = new EvalTrace(new Exporter(), List.of())) {
                session.answer("Create a course", trace);
                String answer = session.answer("Add an academic task for that course", trace);
                assertTrue(answer.contains("course is still awaiting confirmation"));
                assertTrue(answer.contains("create only the proposed course"));
                assertTrue(session.controller().getCourses().isEmpty());
                assertTrue(session.controller().getTasks().isEmpty());
                session.answer("confirm", trace);
                assertEquals(1, session.controller().getCourses().size());
                assertTrue(session.controller().getTasks().isEmpty());
                assertTrue(session.answer("Now propose the academic task", trace).contains("Proposed add_task"));
                assertTrue(session.controller().getTasks().isEmpty());
                session.answer("confirm", trace);
                assertEquals(1, session.controller().getTasks().size());
                assertTrue(replies.isEmpty());
            }
        }
    }

    @Test void dateOnlyDeadlineRequestsTimeAndNeverCreatesAnImplicitTask() {
        String task = "{\"title\":\"Read notes\",\"deadline\":\"2026-12-05\",\"estimatedHours\":2,"
                + "\"difficulty\":3,\"importance\":\"MEDIUM\",\"kind\":\"GENERAL\"}";
        var replies = new ArrayDeque<>(List.of(command("add_task", task),
                command("add_task", task.replace("2026-12-05", "2026-12-05T18:30"))));
        try (var session = session(directory, (s, p) -> replies.remove()); var trace = new EvalTrace(new Exporter(), List.of())) {
            String answer = session.answer("Add a task due December 5", trace);
            assertTrue(answer.contains("What time should be used for the deadline"));
            assertFalse(answer.contains("could not be parsed"));
            assertTrue(session.controller().getTasks().isEmpty());
            assertTrue(session.answer("confirm", trace).contains("no pending action"));
            assertTrue(session.answer("Use 18:30 on December 5", trace).contains("Proposed add_task"));
            session.answer("confirm", trace);
            assertEquals(java.time.LocalDateTime.of(2026, 12, 5, 18, 30), session.controller().getTasks().get(0).getDeadline());
        }
    }

    @Test void unrelatedGeneralTaskCanReplacePendingCourseWithoutCreatingIt() {
        var replies = new ArrayDeque<>(List.of(command("add_course", "{\"code\":\"MATH201\",\"name\":\"Mathematics\"}"),
                command("add_task", "{\"title\":\"Laundry\",\"deadline\":\"2026-12-05T17:00\",\"estimatedHours\":1,"
                        + "\"difficulty\":1,\"importance\":\"LOW\",\"kind\":\"GENERAL\"}")));
        try (var session = session(directory, (s, p) -> replies.remove()); var trace = new EvalTrace(new Exporter(), List.of())) {
            session.answer("Propose a course", trace);
            assertTrue(session.answer("Instead add a personal task", trace).contains("Proposed add_task"));
            session.answer("confirm", trace);
            assertTrue(session.controller().getCourses().isEmpty());
            assertEquals(1, session.controller().getTasks().size());
        }
    }
}
