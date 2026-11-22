package com.planpilot.ai;

import com.planpilot.domain.*;
import com.planpilot.service.ReplanOption;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ReplanResponseTest {
    private static final String VALID = """
            {"impactSummary":"Some work remains.","recommendedOption":"RESCHEDULE_INCOMPLETE_WORK",
             "rationale":"Plan the remaining work while retaining history."}
            """;
    private final Task task = new GeneralTask("Read notes", LocalDateTime.of(2026, 12, 10, 17, 0),
            2, 3, PriorityLevel.MEDIUM);
    private final Schedule schedule = new Schedule("test-schedule", LocalDate.of(2026, 12, 9), LocalDate.of(2026, 12, 10));

    private ReplanRecommendation recommend(LLMClient client) {
        return new PlanningAgent(client).suggestReplanningOption(schedule, List.of(task), List.of(),
                new UserPreferences(60, StudyPeriod.ANY, 10));
    }

    @Test void acceptsFencedJsonAndHarmlessEnumWhitespaceWithoutAnotherRequest() {
        AtomicInteger calls = new AtomicInteger();
        var result = recommend((system, prompt) -> {
            calls.incrementAndGet();
            return "```json\n" + VALID.replace("RESCHEDULE_INCOMPLETE_WORK", " reschedule_incomplete_work ") + "```";
        });
        assertEquals(ReplanOption.RESCHEDULE_INCOMPLETE_WORK, result.recommendedOption());
        assertEquals(1, calls.get());
    }

    @Test void invalidFirstReplyGetsOneSchemaConstrainedRetryWithSameFactsAndNoApplication() {
        var prompts = new java.util.ArrayList<String>();
        var systems = new java.util.ArrayList<String>();
        var schemas = new java.util.ArrayList<Map<String, Object>>();
        var result = recommend(new LLMClient() {
            @Override public String generateText(String system, String prompt) {
                throw new AssertionError("Replanning should request a structured response");
            }
            @Override public String generateJson(String system, String prompt, Map<String, Object> schema) {
                prompts.add(prompt); systems.add(system); schemas.add(schema);
                return prompts.size() == 1 ? "sensitive malformed response" : VALID;
            }
        });
        assertEquals(2, prompts.size());
        assertEquals(prompts.get(0), prompts.get(1));
        assertTrue(systems.get(1).contains("previous reply"));
        assertFalse(systems.get(1).contains("sensitive malformed response"));
        assertEquals(schemas.get(0), schemas.get(1));
        assertEquals(List.of("impactSummary", "recommendedOption", "rationale"), schemas.get(0).get("required"));
        var properties = (Map<?, ?>) schemas.get(0).get("properties");
        var option = (Map<?, ?>) properties.get("recommendedOption");
        assertEquals(java.util.Arrays.stream(ReplanOption.values()).map(Enum::name).toList(), option.get("enum"));
        assertEquals(ReplanOption.RESCHEDULE_INCOMPLETE_WORK, result.recommendedOption());
        assertTrue(schedule.getStudyBlocks().isEmpty());
        assertEquals(ScheduleStatus.CURRENT, schedule.getStatus());
        assertEquals(2, task.getRemainingHours());
    }

    @Test void repeatedInvalidRepliesAreRejectedAfterTwoCallsWithoutExposingRawOutput() {
        String[] responses = {null, "", "not-json sensitive text", "[]", "{}",
                VALID.replace("Some work remains.", " "),
                VALID.replace("RESCHEDULE_INCOMPLETE_WORK", "MOVE_TASK_DEADLINES"),
                VALID + " {}", VALID + " explanation outside JSON"};
        for (String response : responses) {
            AtomicInteger calls = new AtomicInteger();
            var error = assertThrows(LLMClientException.class, () -> recommend((system, prompt) -> {
                calls.incrementAndGet(); return response;
            }));
            assertEquals(2, calls.get());
            assertTrue(error.getMessage().contains("Your schedule was not changed"));
            assertTrue(error.getMessage().contains("manual replanning"));
            assertFalse(error.getMessage().contains("sensitive text"));
            assertTrue(schedule.getStudyBlocks().isEmpty());
            assertEquals(2, task.getRemainingHours());
        }
    }

    @ParameterizedTest @EnumSource(ReplanOption.class)
    void everySupportedOptionRemainsAdvisory(ReplanOption option) {
        var result = recommend((system, prompt) -> VALID.replace("RESCHEDULE_INCOMPLETE_WORK", option.name()));
        assertEquals(option, result.recommendedOption());
        assertTrue(schedule.getStudyBlocks().isEmpty());
        assertEquals(2, task.getRemainingHours());
    }

    @Test void networkFailureDoesNotTriggerAFormatRepairLoop() {
        AtomicInteger calls = new AtomicInteger();
        var failure = new LLMClientException("Gemini is temporarily unavailable.");
        assertSame(failure, assertThrows(LLMClientException.class, () -> recommend((system, prompt) -> {
            calls.incrementAndGet(); throw failure;
        })));
        assertEquals(1, calls.get());
    }
}
