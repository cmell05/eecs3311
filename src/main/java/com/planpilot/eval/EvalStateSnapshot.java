package com.planpilot.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.planpilot.controller.PlanPilotController;
import com.planpilot.domain.AcademicTask;

/** Explicit DTO projection avoids recursive model graphs and exposes only application state. */
public final class EvalStateSnapshot {
    private EvalStateSnapshot() { }
    /** Readable interpretation of saved facts; never an independent feasibility claim. */
    static String summary(com.fasterxml.jackson.databind.JsonNode state) {
        int completed = 0; double remaining = 0; double confirmed = 0; double inferred = 0;
        for (var task : state.path("tasks")) {
            if (task.path("status").asText().equals("COMPLETED")) completed++;
            remaining += task.path("remainingHours").asDouble();
            confirmed += task.path("confirmedHours").asDouble();
            inferred += task.path("inferredHours").asDouble();
        }
        String summary = String.format(java.util.Locale.ROOT,
                "Saved: %d courses, %d tasks (%d completed, %d incomplete), %d availability entries, %d study sessions. "
                        + "Confirmed work: %.2f hours; tentative inferred work: %.2f hours; remaining task effort: %.2f hours. ",
                state.path("courses").size(), state.path("tasks").size(), completed,
                state.path("tasks").size() - completed, state.path("availability").size(), state.path("sessions").size(),
                confirmed, inferred, remaining);
        if (!state.has("schedule")) return summary
                + "No schedule has been generated, so feasibility has not been assessed. "
                + "Save any missing tasks and available time, then request and confirm schedule generation. "
                + "Proposals are not saved records.";
        if (state.has("workloadDeficitHours")) summary += String.format(java.util.Locale.ROOT,
                "The saved plan is incomplete: %.2f hours were reported unscheduled. Review recovery options; changes require confirmation. ",
                state.path("workloadDeficitHours").asDouble());
        else if (state.path("schedule").path("status").asText().equals("OUTDATED")) summary +=
                "The saved schedule is outdated; its feasibility for the current workload is not assured. Explicitly request and confirm replanning. ";
        else summary += "The saved schedule has no recorded workload deficit. This is the saved planning result, not a new feasibility check. ";
        return summary + "Preferences: maximum session " + state.path("preferences").path("maxSessionMinutes").asInt()
                + " minutes, break " + state.path("preferences").path("breakMinutes").asInt()
                + " minutes, preferred period " + state.path("preferences").path("preferredPeriod").asText()
                + ". No separate soft-preference score has been calculated here.";
    }
    static ObjectNode read(PlanPilotController controller) {
        ObjectMapper json = new ObjectMapper();
        ObjectNode root = json.createObjectNode();
        var courses = root.putArray("courses");
        controller.getCourses().forEach(c -> courses.addObject().put("id", c.getId()).put("code", c.getCode()).put("name", c.getName()));
        var tasks = root.putArray("tasks");
        controller.getTasks().forEach(t -> {
            var n = tasks.addObject().put("id", t.getId()).put("title", t.getTitle())
                    .put("deadline", t.getDeadline().toString()).put("estimatedHours", t.getEstimatedHours())
                    .put("remainingHours", t.getRemainingHours()).put("completedHours", t.getCompletedHours())
                    .put("confirmedHours", controller.getConfirmedHours(t)).put("inferredHours", controller.getInferredHours(t))
                    .put("originalEstimate", controller.getOriginalEstimate(t)).put("difficulty", t.getDifficulty())
                    .put("importance", t.getUserImportance().name()).put("status", t.getStatus().name());
            if (t.getDeferredUntil() != null) n.put("deferredUntil", t.getDeferredUntil().toString());
            if (t instanceof AcademicTask a) n.put("kind", "ACADEMIC").put("course", a.getCourse().getCode())
                    .put("assessmentWeight", a.getAssessmentWeight()).put("academicType", a.getTaskType().name());
            else n.put("kind", "GENERAL");
        });
        var availability = root.putArray("availability");
        controller.getAvailability(java.time.LocalDateTime.MIN, java.time.LocalDateTime.MAX).forEach(a ->
                availability.addObject().put("id", a.getId()).put("start", a.getStart().toString())
                        .put("end", a.getEnd().toString()).put("type", a.getType().name()));
        var prefs = controller.getUserPreferences();
        root.putObject("preferences").put("maxSessionMinutes", prefs.getMaxSessionLength())
                .put("breakMinutes", prefs.getBreakLength()).put("preferredPeriod", prefs.getPreferredStudyPeriod().name());
        controller.getCurrentSchedule().ifPresent(s -> root.putObject("schedule").put("id", s.getId())
                .put("start", s.getStartDate().toString()).put("end", s.getEndDate().toString()).put("status", s.getStatus().name()));
        controller.getCurrentInfeasibility().ifPresent(f -> root.put("workloadDeficitHours", f.getWorkloadDeficitHours())
                .put("infeasibilityReason", f.getMessage()));
        var sessions = root.putArray("sessions");
        controller.getProgressSessions().forEach(b -> sessions.addObject().put("id", b.getId()).put("task", b.getTask().getTitle())
                .put("taskId", b.getTask().getId()).put("start", b.getStart().toString()).put("end", b.getEnd().toString())
                .put("durationHours", b.durationHours()).put("status", b.getProgressStatus().name()).put("inferred", b.isInferred()));
        var records = root.putArray("progressHistory");
        controller.getProgressSessions().stream().map(b -> b.getTask())
                .collect(java.util.stream.Collectors.toMap(t -> t.getId(), t -> t, (a, b) -> a))
                .values().forEach(t -> controller.getProgressHistory(t).forEach(r -> records.addObject()
                        .put("sessionId", r.getStudyBlock().getId()).put("taskId", t.getId())
                        .put("hours", r.getCompletedHours()).put("status", r.getStatus().name())
                        .put("inferred", r.isInferred()).put("recordedAt", r.getRecordedAt().toString())));
        return root;
    }
}
