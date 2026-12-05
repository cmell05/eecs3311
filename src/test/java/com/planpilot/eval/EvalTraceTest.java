package com.planpilot.eval;

import io.opentelemetry.api.common.AttributeKey;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static com.planpilot.eval.EvalTestSupport.*;

class EvalTraceTest {
    @Test void successfulDeliveryIsCheckedAndToolObservationsContainExecutedArgumentsAndResults() {
        var exporter = new Exporter();
        try (var trace = new EvalTrace(exporter, List.of("model-secret", "otlp-secret"))) {
            assertFalse(trace.delivered(), "No spans exported is not success");
            String actual = trace.observe("execute_tool", "lookup", "{\"query\":\"model-secret\"}",
                    () -> "actual result otlp-secret", s -> s);
            assertEquals("actual result otlp-secret", actual, "Tracing must not alter application results");
            var model = trace.modelSpan("model-secret", "input"); model.end();
            assertTrue(trace.delivered());
        }
        var span = exporter.spans.get(0);
        assertEquals("{\"query\":\"[REDACTED]\"}", span.getAttributes().get(AttributeKey.stringKey("gen_ai.tool.call.arguments")));
        assertEquals("actual result [REDACTED]", span.getAttributes().get(AttributeKey.stringKey("gen_ai.tool.call.result")));
        assertEquals("chat [REDACTED]", exporter.spans.get(1).getName());
        assertEquals("[REDACTED]", exporter.spans.get(1).getAttributes().get(AttributeKey.stringKey("gen_ai.request.model")));
    }

    @Test void failedExporterAndUnavailableSettingsNeverClaimSuccess() {
        var exporter = new Exporter(); exporter.success = false;
        try (var trace = new EvalTrace(exporter, List.of())) {
            trace.observe("execute_tool", "read", "{}", () -> "value", s -> s);
            assertFalse(trace.delivered());
        }
        try (var trace = EvalTrace.fromSettings(node("{}"), "model-secret")) {
            trace.observe("execute_tool", "read", "{}", () -> "value", s -> s);
            assertFalse(trace.delivered());
        }
    }

    @Test void errorsAreObservedWithCredentialsRedactedAndStillPropagate() {
        var exporter = new Exporter();
        try (var trace = new EvalTrace(exporter, List.of("secret"))) {
            assertThrows(IllegalArgumentException.class, () -> trace.observe("execute_tool", "update", "{}", () -> {
                throw new IllegalArgumentException("Invalid secret");
            }, Object::toString));
        }
        var span = exporter.spans.get(0);
        assertEquals(io.opentelemetry.api.trace.StatusCode.ERROR, span.getStatus().getStatusCode());
        assertFalse(span.getStatus().getDescription().contains("secret"));
        assertEquals("IllegalArgumentException", span.getAttributes().get(AttributeKey.stringKey("error.type")));
    }
}
