package com.planpilot.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.planpilot.controller.PlanPilotController;
import com.planpilot.domain.*;
import com.planpilot.service.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/** Boundary conversion and controller delegation only. All business rules remain in existing services. */
final class EvalToolRegistry {
    static final Map<String, String> TOOLS = Map.ofEntries(
            Map.entry("state", "Read current courses, tasks, availability, schedule, sessions and progress; no arguments."),
            Map.entry("add_course", "code, name"), Map.entry("update_course", "course, code, name"),
            Map.entry("delete_course", "course"), Map.entry("add_task", "title, deadline, estimatedHours, difficulty, importance, kind; ACADEMIC also course, assessmentWeight, academicType"),
            Map.entry("parse_task", "description: natural-language task text; uses existing F03 and proposes a task, never saves"),
            Map.entry("update_task", "task plus optional title, deadline, estimatedHours, difficulty, importance, course, assessmentWeight, academicType"),
            Map.entry("delete_task", "task"), Map.entry("add_availability", "start, end, type"),
            Map.entry("update_availability", "availability, start, end, type"), Map.entry("delete_availability", "availability"),
            Map.entry("generate_schedule", "startDate, endDate: inclusive ISO dates"),
            Map.entry("record_progress", "session, status COMPLETED/PARTIAL/SKIPPED; hours required only for PARTIAL"),
            Map.entry("set_preferences", "maxSessionMinutes, breakMinutes, preferredPeriod"),
            Map.entry("estimate_effort", "task: actual saved task; advice only, apply later via update_task"),
            Map.entry("explain_schedule", "question: requires existing schedule; advice only"),
            Map.entry("recommend_replan", "No arguments; requires schedule; advice only"),
            Map.entry("recovery_advice", "No arguments; requires a current infeasibility; advice only"),
            Map.entry("replan", "option: REPLAN_ENTIRE_WINDOW/RESCHEDULE_INCOMPLETE_WORK/EXTEND_PLANNING_WINDOW/KEEP_CURRENT_SCHEDULE"),
            Map.entry("recover", "action: ADD_AVAILABILITY(start,end), EXTEND_PLANNING_WINDOW(endDate), DEFER_LOWER_PRIORITY_TASK(task), KEEP_CURRENT_CONSTRAINTS"),
            Map.entry("resume_task", "task"), Map.entry("clarify", "question: ask user for missing data or refuse unsupported/unsafe requests"));
    private static final java.util.Set<String> QUERIES = java.util.Set.of("state", "parse_task", "estimate_effort",
            "explain_schedule", "recommend_replan", "recovery_advice");
    private final PlanPilotController controller;
    private final ObjectMapper json = new ObjectMapper();

    EvalToolRegistry(PlanPilotController controller) { this.controller = controller; }
    boolean isQuery(String operation) { return QUERIES.contains(operation); }
    ObjectNode state() { return EvalStateSnapshot.read(controller); }

    JsonNode query(String operation, JsonNode a) {
        return switch (operation) {
            case "state" -> {
                ObjectNode snapshot = state();
                yield snapshot.put("summary", EvalStateSnapshot.summary(snapshot));
            }
            case "estimate_effort" -> {
                var t = task(text(a, "task"));
                yield json.createObjectNode().put("suggestedHours", controller.requestEffortSuggestion(t))
                        .put("personalized", controller.hasPersonalizedEffortHistory(t)).put("applied", false);
            }
            case "explain_schedule" -> {
                requireSchedule();
                yield json.createObjectNode().put("explanation", controller.explainSchedule(text(a, "question")));
            }
            case "recommend_replan" -> {
                requireSchedule();
                yield json.valueToTree(controller.requestReplanRecommendation());
            }
            case "recovery_advice" -> {
                var failure = controller.getCurrentInfeasibility()
                        .orElseThrow(() -> new IllegalStateException(recoveryGuidance()));
                yield json.valueToTree(controller.requestRecoverySuggestions(failure));
            }
            case "parse_task" -> {
                var p = controller.parseNaturalLanguageTask(text(a, "description"));
                ObjectNode n = json.createObjectNode().put("title", p.title()).put("deadline", p.deadline().toString())
                        .put("estimatedHours", p.estimatedHours()).put("difficulty", p.difficulty())
                        .put("importance", p.importance().name()).put("kind", p.taskKind().name());
                if (p.taskKind() == com.planpilot.ai.ParsedTaskKind.ACADEMIC) {
                    if (p.courseCode() == null || p.assessmentWeight() == null || p.academicTaskType() == null)
                        throw new IllegalArgumentException("Provide an existing course, assessment weight and academic type before creating this task.");
                    n.put("course", p.courseCode()).put("assessmentWeight", p.assessmentWeight()).put("academicType", p.academicTaskType().name());
                }
                yield n;
            }
            default -> throw new IllegalArgumentException("Unsupported read operation.");
        };
    }

    record PendingAction(String operation, JsonNode arguments, String before, Runnable apply) { }

    PendingAction prepare(String operation, JsonNode a) {
        Runnable action = switch (operation) {
            case "add_course" -> {
                var c = new Course(text(a, "code"), text(a, "name")); yield () -> controller.addCourse(c);
            }
            case "update_course" -> {
                var c = course(text(a, "course"));
                var edited = new Course(c.getId(), text(a, "code"), text(a, "name")); yield () -> controller.updateCourse(edited);
            }
            case "delete_course" -> { var c = course(text(a, "course")); yield () -> controller.deleteCourse(c.getId()); }
            case "add_task" -> { Task t = newTask(a); yield () -> controller.addTask(t); }
            case "update_task" -> {
                Task t = task(text(a, "task"));
                if (a.has("kind") && !text(a, "kind").equalsIgnoreCase(t instanceof AcademicTask ? "ACADEMIC" : "GENERAL"))
                    throw new IllegalArgumentException("Changing task kind is unsupported. Create the appropriate task kind instead.");
                String title = optionalText(a, "title", t.getTitle());
                LocalDateTime due = dateTime(optionalText(a, "deadline", t.getDeadline().toString()), "deadline");
                double hours = optionalNumber(a, "estimatedHours", t.getEstimatedHours());
                int difficulty = optionalInt(a, "difficulty", t.getDifficulty());
                PriorityLevel importance = enumeration(PriorityLevel.class, optionalText(a, "importance", t.getUserImportance().name()));
                Task edited = t instanceof AcademicTask academic
                        ? new AcademicTask(t.getId(), title, due, hours, difficulty, importance,
                        a.has("course") ? course(text(a, "course")) : academic.getCourse(),
                        optionalNumber(a, "assessmentWeight", academic.getAssessmentWeight()),
                        enumeration(AcademicTaskType.class, optionalText(a, "academicType", academic.getTaskType().name())))
                        : new GeneralTask(t.getId(), title, due, hours, difficulty, importance);
                if (!(t instanceof AcademicTask) && (a.has("course") || a.has("assessmentWeight") || a.has("academicType")))
                    throw new IllegalArgumentException("General tasks have no academic fields.");
                yield () -> controller.updateTask(edited);
            }
            case "delete_task" -> { var t = task(text(a, "task")); yield () -> controller.deleteTask(t.getId()); }
            case "add_availability" -> { var b = availability(a, null); yield () -> controller.addAvailability(b); }
            case "update_availability" -> {
                var old = entry(text(a, "availability")); var b = availability(a, old.getId());
                yield () -> controller.updateAvailability(b);
            }
            case "delete_availability" -> { var b = entry(text(a, "availability")); yield () -> controller.deleteAvailability(b.getId()); }
            case "generate_schedule" -> {
                LocalDate start = LocalDate.parse(text(a, "startDate")), end = LocalDate.parse(text(a, "endDate"));
                yield () -> controller.generateSchedule(start, end);
            }
            case "record_progress" -> {
                if (controller.getProgressSessions().isEmpty())
                    throw new IllegalStateException("There are no study sessions to update. Save a task and available time, "
                            + "then request and confirm schedule generation. Select a real session afterward; no progress was recorded.");
                StudyBlock b = find(controller.getProgressSessions(), text(a, "session"), StudyBlock::getId);
                ProgressStatus status = enumeration(ProgressStatus.class, text(a, "status"));
                if (status == ProgressStatus.PLANNED) throw new IllegalArgumentException("Choose COMPLETED, PARTIAL or SKIPPED.");
                double hours = status == ProgressStatus.COMPLETED ? b.durationHours() : status == ProgressStatus.SKIPPED ? 0 : number(a, "hours");
                yield () -> controller.updateProgress(b, status, hours);
            }
            case "set_preferences" -> {
                var p = new UserPreferences(integer(a, "maxSessionMinutes"), enumeration(StudyPeriod.class, text(a, "preferredPeriod")), integer(a, "breakMinutes"));
                yield () -> controller.updateUserPreferences(p);
            }
            case "replan" -> { requireSchedule(); var option = enumeration(ReplanOption.class, text(a, "option")); yield () -> controller.requestReplan(option); }
            case "recover" -> {
                var failure = controller.getCurrentInfeasibility().orElseThrow(() -> new IllegalStateException(recoveryGuidance()));
                var kind = enumeration(com.planpilot.ai.RecoveryAction.class, text(a, "action"));
                var request = new RecoveryRequest(failure.getPartialSchedule().getId(), kind,
                        kind == com.planpilot.ai.RecoveryAction.ADD_AVAILABILITY ? new AvailabilityBlock(dateTime(text(a, "start"), "start"), dateTime(text(a, "end"), "end"), AvailabilityType.AVAILABLE) : null,
                        kind == com.planpilot.ai.RecoveryAction.EXTEND_PLANNING_WINDOW ? LocalDate.parse(text(a, "endDate")) : null,
                        kind == com.planpilot.ai.RecoveryAction.DEFER_LOWER_PRIORITY_TASK ? task(text(a, "task")).getId() : null);
                yield () -> controller.applyRecovery(request);
            }
            case "resume_task" -> { var t = task(text(a, "task")); yield () -> controller.resumeTask(t.getId()); }
            default -> throw new IllegalArgumentException("Unsupported action; no arbitrary tools are available.");
        };
        return new PendingAction(operation, a.deepCopy(), state().toString(), action);
    }

    JsonNode apply(PendingAction pending) {
        if (!pending.before().equals(state().toString())) throw new IllegalStateException("Planning data changed. Request and review the action again.");
        try { pending.apply().run(); }
        catch (ScheduleInfeasibleException deficit) {
            return json.createObjectNode().put("status", "infeasible").put("message", deficit.getMessage())
                    .put("workloadDeficitHours", deficit.getWorkloadDeficitHours()).set("state", state());
        }
        return json.createObjectNode().put("status", "applied").set("state", state());
    }

    private Task newTask(JsonNode a) {
        String title = text(a, "title"); LocalDateTime deadline = dateTime(text(a, "deadline"), "deadline");
        double hours = number(a, "estimatedHours"); int difficulty = integer(a, "difficulty");
        PriorityLevel importance = enumeration(PriorityLevel.class, text(a, "importance"));
        String kind = text(a, "kind").toUpperCase(Locale.ROOT);
        if (kind.equals("ACADEMIC")) return new AcademicTask(title, deadline, hours, difficulty, importance,
                course(text(a, "course")), number(a, "assessmentWeight"), enumeration(AcademicTaskType.class, text(a, "academicType")));
        if (!kind.equals("GENERAL")) throw new IllegalArgumentException("Choose ACADEMIC or GENERAL.");
        if (a.has("course") || a.has("assessmentWeight") || a.has("academicType")) throw new IllegalArgumentException("General tasks have no academic fields.");
        return new GeneralTask(title, deadline, hours, difficulty, importance);
    }

    private AvailabilityBlock availability(JsonNode a, String id) {
        var start = dateTime(text(a, "start"), "start"); var end = dateTime(text(a, "end"), "end");
        var type = enumeration(AvailabilityType.class, text(a, "type"));
        return id == null ? new AvailabilityBlock(start, end, type) : new AvailabilityBlock(id, start, end, type);
    }
    private Course course(String ref) { return find(controller.getCourses(), ref, Course::getId, Course::getCode, Course::getName); }

    private void requireSchedule() {
        if (controller.getCurrentSchedule().isEmpty()) throw new IllegalStateException(
                "No schedule has been generated. Save tasks and available time, then request and confirm schedule generation first. "
                        + "Feasibility has not been assessed; no schedule was created or changed by this request.");
    }

    private String recoveryGuidance() {
        return controller.getCurrentSchedule().isEmpty()
                ? "No schedule or detected workload deficit exists, so no recovery action can be proposed. "
                + "Save tasks and available time, then request and confirm schedule generation. "
                + "If work does not fit, review the reported deficit before choosing a recovery action. Nothing was changed."
                : "The current schedule has no recorded workload deficit requiring recovery. "
                + "Review the saved schedule; if it is outdated, explicitly request and confirm replanning first. "
                + "No recovery action has been proposed or applied.";
    }

    private static LocalDateTime dateTime(String value, String field) {
        try { return LocalDateTime.parse(value); }
        catch (java.time.format.DateTimeParseException invalid) {
            try { LocalDate.parse(value); }
            catch (java.time.format.DateTimeParseException malformed) {
                throw new IllegalArgumentException("Provide a valid " + field + " date and time (YYYY-MM-DDTHH:MM).");
            }
            throw new IllegalArgumentException("What time should be used for the " + field
                    + " on " + value + "? Provide the date and time (YYYY-MM-DDTHH:MM); no time was assumed.");
        }
    }
    private Task task(String ref) { return find(controller.getTasks(), ref, Task::getId, Task::getTitle); }
    private AvailabilityBlock entry(String ref) { return find(controller.getAvailability(LocalDateTime.MIN, LocalDateTime.MAX), ref, AvailabilityBlock::getId); }
    @SafeVarargs private static <T> T find(List<T> values, String ref, Function<T, String>... names) {
        var matches = values.stream().filter(v -> java.util.Arrays.stream(names).anyMatch(n -> n.apply(v).equalsIgnoreCase(ref))).toList();
        if (matches.size() != 1) throw new IllegalArgumentException("Select one existing record; the reference is missing or ambiguous.");
        return matches.get(0);
    }
    static String text(JsonNode a, String field) {
        if (!a.path(field).isTextual() || a.path(field).asText().isBlank()) throw new IllegalArgumentException("Provide " + field + ".");
        return a.path(field).asText().trim();
    }
    private static double number(JsonNode a, String field) {
        if (!a.path(field).isNumber() || !Double.isFinite(a.path(field).asDouble())) throw new IllegalArgumentException("Provide a finite number for " + field + ".");
        return a.path(field).asDouble();
    }
    private static int integer(JsonNode a, String field) {
        if (!a.path(field).isIntegralNumber() || !a.path(field).canConvertToInt()) throw new IllegalArgumentException("Provide an integer for " + field + ".");
        return a.path(field).asInt();
    }
    private static String optionalText(JsonNode a, String f, String fallback) { return a.has(f) ? text(a, f) : fallback; }
    private static double optionalNumber(JsonNode a, String f, double fallback) { return a.has(f) ? number(a, f) : fallback; }
    private static int optionalInt(JsonNode a, String f, int fallback) { return a.has(f) ? integer(a, f) : fallback; }
    private static <E extends Enum<E>> E enumeration(Class<E> type, String value) { return Enum.valueOf(type, value.toUpperCase(Locale.ROOT)); }
}
