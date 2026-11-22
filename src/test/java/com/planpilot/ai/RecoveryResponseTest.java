package com.planpilot.ai;

import com.planpilot.domain.Schedule;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RecoveryResponseTest {
    private static final String VALID = """
            {"summary":"More study time is needed before the deadline.","suggestions":[
             {"action":"ADD_AVAILABILITY","explanation":"Add an hour before the task deadline."}]}
            """;
    private final Schedule schedule = new Schedule("partial", LocalDate.of(2026, 11, 22), LocalDate.of(2026, 12, 26));

    private RecoveryPlan recover(LLMClient client) {
        return new PlanningAgent(client).suggestRecovery(50.0 / 60, schedule, List.of(), List.of());
    }

    @Test void acceptsFencesAndHarmlessActionFormatting() {
        AtomicInteger calls = new AtomicInteger();
        var advice = recover((system, prompt) -> {
            calls.incrementAndGet();
            return "```JSON\n" + VALID.replace("ADD_AVAILABILITY", " add_availability ") + "```";
        });
        assertEquals(RecoveryAction.ADD_AVAILABILITY, advice.suggestions().get(0).action());
        assertEquals(1, calls.get());
    }

    @Test void malformedReplyGetsExactlyOneStructuredRetryUsingTheSameFacts() {
        var prompts = new java.util.ArrayList<String>();
        var schemas = new java.util.ArrayList<Map<String, Object>>();
        var advice = recover(new LLMClient() {
            @Override public String generateText(String system, String prompt) {
                throw new AssertionError("Recovery must request structured output");
            }
            @Override public String generateJson(String system, String prompt, Map<String, Object> schema) {
                prompts.add(prompt); schemas.add(schema);
                assertFalse(system.contains("private malformed response"));
                return prompts.size() == 1 ? "private malformed response" : VALID;
            }
        });
        assertEquals(2, prompts.size());
        assertEquals(prompts.get(0), prompts.get(1));
        assertEquals(schemas.get(0), schemas.get(1));
        assertEquals(List.of("summary", "suggestions"), schemas.get(0).get("required"));
        var properties = (Map<?, ?>) schemas.get(0).get("properties");
        var suggestions = (Map<?, ?>) properties.get("suggestions");
        assertEquals(1, suggestions.get("minItems"));
        assertEquals(4, suggestions.get("maxItems"));
        var item = (Map<?, ?>) suggestions.get("items");
        var itemProperties = (Map<?, ?>) item.get("properties");
        var action = (Map<?, ?>) itemProperties.get("action");
        assertEquals(java.util.Arrays.stream(RecoveryAction.values()).map(Enum::name).toList(), action.get("enum"));
        assertEquals(RecoveryAction.ADD_AVAILABILITY, advice.suggestions().get(0).action());
        assertTrue(schedule.getStudyBlocks().isEmpty());
    }

    @Test void invalidRepeatedResponsesStopWithoutChangingStateOrInventingAdvice() {
        String[] badReplies = {null, "", "private malformed response", "[]", "{}", VALID + " {}",
                VALID.replace("ADD_AVAILABILITY", "CHANGE_DEADLINES"),
                "{\"summary\":\"Shortfall\",\"suggestions\":[]}",
                "{\"summary\":\"Shortfall\",\"suggestions\":[{\"action\":\"ADD_AVAILABILITY\",\"explanation\":\" \"}]}",
                "{\"summary\":\"Shortfall\",\"suggestions\":[{\"action\":\"ADD_AVAILABILITY\",\"explanation\":\"One\"},"
                        + "{\"action\":\"ADD_AVAILABILITY\",\"explanation\":\"Two\"}]}"};
        for (String reply : badReplies) {
            AtomicInteger calls = new AtomicInteger();
            var failure = assertThrows(LLMClientException.class, () -> recover((system, prompt) -> {
                calls.incrementAndGet(); return reply;
            }));
            assertEquals(2, calls.get());
            assertTrue(failure.getMessage().contains("Choose a manual recovery action"));
            assertFalse(failure.getMessage().contains("private malformed response"));
            assertTrue(schedule.getStudyBlocks().isEmpty());
        }
    }

    @Test void acceptsEverySupportedRecoveryActionWithoutApplyingIt() {
        for (RecoveryAction action : RecoveryAction.values()) {
            var advice = recover((system, prompt) -> VALID.replace("ADD_AVAILABILITY", action.name()));
            assertEquals(action, advice.suggestions().get(0).action());
            assertTrue(schedule.getStudyBlocks().isEmpty());
        }
    }

    @Test void providerErrorsDoNotTriggerFormatRepairRequests() {
        AtomicInteger calls = new AtomicInteger();
        var expected = new LLMClientException("Gemini is temporarily unavailable.");
        assertSame(expected, assertThrows(LLMClientException.class, () -> recover((system, prompt) -> {
            calls.incrementAndGet(); throw expected;
        })));
        assertEquals(1, calls.get());
    }
}
