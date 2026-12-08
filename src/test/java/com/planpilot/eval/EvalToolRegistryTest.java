package com.planpilot.eval;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;
import static com.planpilot.eval.EvalTestSupport.*;

class EvalToolRegistryTest {
    @TempDir Path directory;
    private static final String TASK = "{\"title\":\"Read\",\"deadline\":\"2026-12-05T17:00\",\"estimatedHours\":2,\"difficulty\":3,\"importance\":\"MEDIUM\",\"kind\":\"GENERAL\"}";
    private void apply(EvalToolRegistry tools, String op, String args) { tools.apply(tools.prepare(op, node(args))); }

    @Test void courseCrudUsesExistingValidationAndRejectsStaleConfirmation() {
        var tools = registry(directory);
        var first = tools.prepare("add_course", node("{\"code\":\"EECS3311\",\"name\":\"Design\"}"));
        assertTrue(tools.state().path("courses").isEmpty()); tools.apply(first);
        assertThrows(IllegalStateException.class, () -> tools.apply(first));
        assertThrows(IllegalArgumentException.class, () -> apply(tools, "add_course", "{\"code\":\"eecs3311\",\"name\":\"Duplicate\"}"));
        apply(tools, "update_course", "{\"course\":\"EECS3311\",\"code\":\"EECS3311\",\"name\":\"Software Design\"}");
        assertEquals("Software Design", tools.state().path("courses").get(0).path("name").asText());
        apply(tools, "delete_course", "{\"course\":\"EECS3311\"}"); assertTrue(tools.state().path("courses").isEmpty());
    }

    @Test void bothTaskKindsAndCourseDeletionGuardsComeFromServices() {
        var tools = registry(directory);
        assertThrows(IllegalArgumentException.class, () -> tools.prepare("add_task", node(TASK.replace("GENERAL", "ACADEMIC"))));
        apply(tools, "add_course", "{\"code\":\"EECS3311\",\"name\":\"Design\"}");
        String academic = TASK.replace("GENERAL", "ACADEMIC").replace("\"title\":\"Read\"", "\"title\":\"Assignment\"")
                .replace("}", ",\"course\":\"EECS3311\",\"assessmentWeight\":20,\"academicType\":\"ASSIGNMENT\"}");
        apply(tools, "add_task", academic); apply(tools, "add_task", TASK);
        assertEquals(2, tools.state().path("tasks").size());
        assertThrows(IllegalStateException.class, () -> apply(tools, "delete_course", "{\"course\":\"EECS3311\"}"));
        apply(tools, "update_task", "{\"task\":\"Read\",\"estimatedHours\":3}");
        apply(tools, "delete_task", "{\"task\":\"Read\"}"); assertEquals(1, tools.state().path("tasks").size());
    }

    @Test void invalidEffortAndUnknownToolsCannotChangeState() {
        var tools = registry(directory);
        for (String value : java.util.List.of("-1", "\"NaN\"", "null"))
            assertThrows(IllegalArgumentException.class, () -> apply(tools, "add_task", TASK.replace("\"estimatedHours\":2", "\"estimatedHours\":" + value)));
        assertThrows(IllegalArgumentException.class, () -> tools.prepare("shell", node("{}")));
        assertTrue(tools.state().path("tasks").isEmpty());
    }

    @Test void missingTimesAndMalformedDatesGiveGuidanceWithoutChangingSavedRecords() {
        var tools = registry(directory);
        var missing = assertThrows(IllegalArgumentException.class,
                () -> tools.prepare("add_task", node(TASK.replace("2026-12-05T17:00", "2026-12-05"))));
        assertTrue(missing.getMessage().contains("What time should be used for the deadline"));
        assertTrue(tools.state().path("tasks").isEmpty());
        apply(tools, "add_task", TASK);
        var edit = assertThrows(IllegalArgumentException.class, () -> tools.prepare("update_task",
                node("{\"task\":\"Read\",\"deadline\":\"2026-12-06\"}")));
        assertTrue(edit.getMessage().contains("What time"));
        assertEquals("2026-12-05T17:00", tools.state().path("tasks").get(0).path("deadline").asText());
        for (String value : java.util.List.of("2026-12-04", "not-a-date", "2026-02-30T09:00")) {
            var invalid = assertThrows(IllegalArgumentException.class, () -> tools.prepare("add_availability",
                    node("{\"start\":\"" + value + "\",\"end\":\"2026-12-04T13:00\",\"type\":\"AVAILABLE\"}")));
            assertTrue(invalid.getMessage().contains("start"));
        }
        assertTrue(tools.state().path("availability").isEmpty());
    }

    @Test void availabilityAndScheduleValidationAreDelegatedWithoutChangingPlanner() {
        var tools = registry(directory); apply(tools, "add_task", TASK);
        var args = "{\"start\":\"2026-12-04T09:00\",\"end\":\"2026-12-04T13:00\",\"type\":\"AVAILABLE\"}";
        apply(tools, "add_availability", args);
        assertThrows(IllegalArgumentException.class, () -> apply(tools, "add_availability", args.replace("AVAILABLE", "CLASS")));
        apply(tools, "generate_schedule", "{\"startDate\":\"2026-12-04\",\"endDate\":\"2026-12-05\"}");
        assertEquals(2, tools.state().path("sessions").size());
        assertFalse(tools.state().has("workloadDeficitHours"));
    }

    @Test void completedPartialSkippedCorrectionsDoNotDoubleCountAndHistorySurvivesReplan() {
        var tools = registry(directory); apply(tools, "add_task", TASK);
        apply(tools, "add_availability", "{\"start\":\"2026-12-04T09:00\",\"end\":\"2026-12-04T17:00\",\"type\":\"AVAILABLE\"}");
        apply(tools, "generate_schedule", "{\"startDate\":\"2026-12-04\",\"endDate\":\"2026-12-05\"}");
        String id = tools.state().path("sessions").get(0).path("id").asText();
        String progress = "{\"session\":\"" + id + "\",\"status\":\"COMPLETED\"}";
        apply(tools, "record_progress", progress); apply(tools, "record_progress", progress);
        assertEquals(1, tools.state().path("tasks").get(0).path("confirmedHours").asDouble());
        apply(tools, "record_progress", progress.replace("COMPLETED\"}", "PARTIAL\",\"hours\":0.5}"));
        assertEquals(1.5, tools.state().path("tasks").get(0).path("remainingHours").asDouble());
        assertThrows(IllegalArgumentException.class, () -> apply(tools, "record_progress", progress.replace("COMPLETED\"}", "PARTIAL\",\"hours\":2}")));
        apply(tools, "record_progress", progress.replace("COMPLETED", "SKIPPED"));
        assertEquals(0, tools.state().path("tasks").get(0).path("confirmedHours").asDouble());
        assertEquals("OUTDATED", tools.state().path("schedule").path("status").asText());
        apply(tools, "replan", "{\"option\":\"RESCHEDULE_INCOMPLETE_WORK\"}");
        assertTrue(tools.state().path("progressHistory").size() >= 3);
        assertEquals("CURRENT", tools.state().path("schedule").path("status").asText());
    }

    @Test void infeasibilityAndManualRecoveryUseRealController() {
        var tools = registry(directory); apply(tools, "add_task", TASK);
        var result = tools.apply(tools.prepare("generate_schedule", node("{\"startDate\":\"2026-12-04\",\"endDate\":\"2026-12-05\"}")));
        assertEquals("infeasible", result.path("status").asText());
        assertEquals(2, result.path("workloadDeficitHours").asDouble());
        apply(tools, "recover", "{\"action\":\"ADD_AVAILABILITY\",\"start\":\"2026-12-04T09:00\",\"end\":\"2026-12-04T13:00\"}");
        assertFalse(tools.state().has("workloadDeficitHours"));
        assertEquals(2, tools.state().path("sessions").size());
    }

    @Test void effortAdviceUsesExistingEstimatorAndSavedTaskWithoutApplyingIt() {
        var c = com.planpilot.config.PlanPilotApplicationFactory.create(directory.resolve("advice.json"), CLOCK,
                (system, prompt) -> "{\"estimatedHours\":3.25}").controller();
        var tools = new EvalToolRegistry(c); apply(tools, "add_task", TASK);
        var advice = tools.query("estimate_effort", node("{\"task\":\"Read\"}"));
        assertEquals(3.25, advice.path("suggestedHours").asDouble());
        assertFalse(advice.path("applied").asBoolean()); assertFalse(advice.path("personalized").asBoolean());
        assertEquals(2, c.getTasks().get(0).getEstimatedHours());
    }
}
