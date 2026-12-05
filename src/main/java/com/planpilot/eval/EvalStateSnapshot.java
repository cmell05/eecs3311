package com.planpilot.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.planpilot.controller.PlanPilotController;
import com.planpilot.domain.AcademicTask;

/** Explicit DTO projection avoids recursive model graphs and exposes only application state. */
public final class EvalStateSnapshot {
    private EvalStateSnapshot() { }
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
