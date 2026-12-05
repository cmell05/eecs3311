package com.planpilot.eval;

import com.planpilot.ai.LLMClient;
import com.planpilot.ai.LLMClientException;
import io.opentelemetry.api.common.AttributeKey;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static com.planpilot.eval.EvalTestSupport.*;

class TracingLLMClientTest {
    @Test void capturesActualInputsAndOutputsForBothMethodsOnTheCurrentInputOnly() {
        var delegate = new LLMClient() {
            public String generateText(String s, String p) { assertEquals("private-key prompt", p); return "plain reply"; }
            public String generateJson(String s, String p, Map<String, Object> schema) {
                assertEquals(Map.of("type", "object"), schema); return "{\"real\":true}";
            }
        };
        var client = new TracingLLMClient(delegate, "configured-model");
        var one = new Exporter(); var two = new Exporter();
        try (var trace1 = new EvalTrace(one, List.of("private-key")); var trace2 = new EvalTrace(two, List.of())) {
            client.bind(trace1); assertEquals("plain reply", client.generateText("system", "private-key prompt")); client.unbind();
            client.bind(trace2); assertEquals("{\"real\":true}", client.generateJson("system", "other", Map.of("type", "object"))); client.unbind();
            assertTrue(trace1.delivered()); assertTrue(trace2.delivered());
        }
        assertEquals(1, one.spans.size()); assertEquals(1, two.spans.size());
        var s = one.spans.get(0);
        assertEquals("configured-model", s.getAttributes().get(AttributeKey.stringKey("gen_ai.request.model")));
        assertTrue(s.getAttributes().get(AttributeKey.stringKey("gen_ai.input.messages")).contains("[REDACTED] prompt"));
        assertTrue(s.getAttributes().get(AttributeKey.stringKey("gen_ai.output.messages")).contains("plain reply"));
        assertFalse(s.getAttributes().asMap().keySet().stream().anyMatch(k -> k.getKey().contains("usage")), "Do not invent token counts");
        assertThrows(NullPointerException.class, () -> client.generateText("system", "outside scope"));
    }

    @Test void providerFailuresAreRecordedWithoutSyntheticSuccessfulResponses() {
        var client = new TracingLLMClient((s, p) -> { throw new LLMClientException("Failure secret"); }, "test");
        var exporter = new Exporter();
        try (var trace = new EvalTrace(exporter, List.of("secret"))) {
            client.bind(trace);
            assertThrows(LLMClientException.class, () -> client.generateText("system", "request"));
            client.unbind();
        }
        var span = exporter.spans.get(0);
        assertEquals(io.opentelemetry.api.trace.StatusCode.ERROR, span.getStatus().getStatusCode());
        assertNull(span.getAttributes().get(AttributeKey.stringKey("gen_ai.output.messages")));
        assertFalse(span.getStatus().getDescription().contains("secret"));
    }
}
