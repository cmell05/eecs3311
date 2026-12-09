package com.planpilot.eval;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** Evaluation input contracts only; domain validation remains in the services. */
final class EvalCommandContract {
    private EvalCommandContract() { }
    private record Fields(String required, String optional) { }
    private static final Map<String, Fields> OPERATIONS = Map.ofEntries(
            entry("state", "", ""), entry("add_course", "code name", ""),
            entry("update_course", "course code name", ""), entry("delete_course", "course", ""),
            entry("add_task", "title deadline estimatedHours difficulty importance kind", "course assessmentWeight academicType"),
            entry("update_task", "task", "title deadline estimatedHours difficulty importance kind course assessmentWeight academicType"),
            entry("parse_task", "description", ""), entry("delete_task", "task", ""),
            entry("add_availability", "start end type", ""), entry("update_availability", "availability start end type", ""),
            entry("delete_availability", "availability", ""), entry("generate_schedule", "startDate endDate", ""),
            entry("record_progress", "session status", "hours"),
            entry("set_preferences", "maxSessionMinutes breakMinutes preferredPeriod", ""),
            entry("estimate_effort", "task", ""), entry("explain_schedule", "question", ""),
            entry("recommend_replan", "", ""), entry("recovery_advice", "", ""),
            entry("replan", "option", ""), entry("recover", "action", "start end endDate task"),
            entry("resume_task", "task", ""), entry("clarify", "question", ""));

    private static Map.Entry<String, Fields> entry(String op, String required, String optional) {
        return Map.entry(op, new Fields(required, optional));
    }
    private static List<String> words(String value) { return value.isBlank() ? List.of() : List.of(value.split(" ")); }
    private static List<String> required(String op, JsonNode args) {
        var names = new ArrayList<>(words(OPERATIONS.get(op).required()));
        if (op.equals("add_task") && args.path("kind").asText().equalsIgnoreCase("ACADEMIC"))
            names.addAll(List.of("course", "assessmentWeight", "academicType"));
        if (op.equals("record_progress") && args.path("status").asText().equalsIgnoreCase("PARTIAL")) names.add("hours");
        if (op.equals("recover")) switch (args.path("action").asText().toUpperCase(Locale.ROOT)) {
            case "ADD_AVAILABILITY" -> names.addAll(List.of("start", "end"));
            case "EXTEND_PLANNING_WINDOW" -> names.add("endDate");
            case "DEFER_LOWER_PRIORITY_TASK" -> names.add("task");
            default -> { }
        }
        return names;
    }

    private static String type(String field) {
        if (Set.of("estimatedHours", "assessmentWeight", "hours").contains(field)) return "number";
        if (Set.of("difficulty", "maxSessionMinutes", "breakMinutes").contains(field)) return "integer";
        return "string";
    }

    static List<String> problems(String op, JsonNode args) {
        var fields = OPERATIONS.get(op);
        if (fields == null || !args.isObject()) throw new IllegalArgumentException("Unsupported operation envelope.");
        var allowed = new HashSet<>(words(fields.required())); allowed.addAll(words(fields.optional()));
        var problems = new ArrayList<String>();
        for (String name : required(op, args)) {
            if (!args.hasNonNull(name) || args.path(name).isTextual() && args.path(name).asText().isBlank())
                problems.add("Missing " + name);
        }
        args.fieldNames().forEachRemaining(name -> {
            if (!allowed.contains(name)) { problems.add("Unexpected field for this operation"); return; }
            JsonNode v = args.get(name);
            boolean valid = switch (type(name)) {
                case "integer" -> v.isIntegralNumber() && v.canConvertToInt();
                case "number" -> v.isNumber() && Double.isFinite(v.asDouble());
                default -> v.isTextual() && !v.asText().isBlank();
            };
            if (!valid) problems.add("Invalid " + name);
        });
        return problems;
    }

    /** Only the original operation or a real clarification; never a different mutation. */
    static Map<String, Object> repairSchema(String op) {
        if (op.equals("clarify")) return branch("clarify");
        return Map.of("type", "object", "anyOf", List.of(branch(op), branch("clarify")));
    }
    private static Map<String, Object> branch(String op) {
        Fields f = OPERATIONS.get(op);
        var properties = new LinkedHashMap<String, Object>();
        var names = new ArrayList<>(words(f.required())); names.addAll(words(f.optional()));
        for (String name : names) properties.put(name, Map.of("type", type(name)));
        return Map.of("type", "object", "additionalProperties", false, "required", List.of("operation", "arguments"),
                "properties", Map.of("operation", Map.of("type", "string", "enum", List.of(op)),
                        "arguments", Map.of("type", "object", "properties", properties,
                                "required", words(f.required()), "additionalProperties", false)));
    }

    static String clarification(String op, List<String> problems) {
        String subject = switch (op) {
            case "clarify" -> "Please clarify the requested action and provide any missing dates, times or saved record references.";
            case "add_task", "parse_task", "update_task" -> "Please provide the task title, deadline date and time, estimated hours, difficulty and importance; academic tasks also need a saved course, assessment type and weight.";
            case "add_availability", "update_availability" -> "Please provide start and end dates/times and the availability type (AVAILABLE or a fixed commitment).";
            case "generate_schedule" -> "Please provide the planning start and end dates (YYYY-MM-DD).";
            default -> "Please provide the required details for this action.";
        };
        return subject + " I could not interpret the required fields: " + String.join(", ", problems)
                + ". Nothing was saved or changed by this request.";
    }
}
