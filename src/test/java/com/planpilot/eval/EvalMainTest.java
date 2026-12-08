package com.planpilot.eval;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static com.planpilot.eval.EvalTestSupport.*;

class EvalMainTest {
    @TempDir Path directory;
    private int run(String input, ByteArrayOutputStream out, ByteArrayOutputStream errors, EvalMain.Factory factory) {
        return EvalMain.run(new String[]{"--eval-session"}, new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),
                out, new PrintStream(errors, true, StandardCharsets.UTF_8), factory);
    }
    private EvalMain.Context context() {
        return new EvalMain.Context(session(directory, (s, p) -> command("state", "{}")),
                settings -> new EvalTrace(new Exporter(), List.of("secret")));
    }

    @Test void matchingIdsOneResponsePerInputPersistentSessionAndFreshTraceSettings() throws Exception {
        var out = new ByteArrayOutputStream(); var errors = new ByteArrayOutputStream();
        var leases = new ArrayList<String>();
        int code = run("{\"id\":\"first\",\"input\":\"List courses\",\"otlp\":{\"lease\":\"one\"}}\n"
                + "{\"id\":\"second\",\"input\":\"What about tasks?\",\"otlp\":{\"lease\":\"two\"}}\n", out, errors,
                () -> new EvalMain.Context(session(directory, (s, p) -> command("state", "{}")), settings -> {
                    leases.add(settings.path("lease").asText()); return new EvalTrace(new Exporter(), List.of());
                }));
        assertEquals(0, code); assertEquals(List.of("one", "two"), leases);
        var lines = out.toString(StandardCharsets.UTF_8).lines().toList(); assertEquals(2, lines.size());
        assertEquals("first", node(lines.get(0)).path("id").asText());
        assertEquals("second", node(lines.get(1)).path("id").asText());
        assertTrue(node(lines.get(1)).path("telemetry_export_ok").asBoolean());
        assertTrue(errors.toString().isEmpty());
    }

    @Test void exportFailureReturnsActualOutputAndAllowsNextInput() {
        var out = new ByteArrayOutputStream(); var errors = new ByteArrayOutputStream();
        int code = run("{\"id\":\"1\",\"input\":\"List courses\",\"otlp\":{}}\n{\"id\":\"2\",\"input\":\"List tasks\",\"otlp\":{}}\n",
                out, errors, () -> new EvalMain.Context(session(directory, (s, p) -> command("state", "{}")), settings -> new EvalTrace(null, List.of())));
        assertEquals(0, code);
        var lines = out.toString(StandardCharsets.UTF_8).lines().toList(); assertEquals(2, lines.size());
        for (String line : lines) { assertFalse(node(line).path("telemetry_export_ok").asBoolean()); assertTrue(node(line).path("output").asText().contains("courses")); }
    }

    @Test void malformedProtocolExitsNonzeroWithoutEchoingRawInputOrSecrets() {
        for (String input : List.of("private-secret\n", "{}\n", "{\"id\":1,\"input\":\"text\",\"otlp\":{}}\n",
                "{\"id\":\"1\",\"input\":\"\",\"otlp\":{}}\n", "{\"id\":\"1\",\"input\":\"text\",\"otlp\":{}} {}\n")) {
            var out = new ByteArrayOutputStream(); var errors = new ByteArrayOutputStream();
            assertEquals(1, run(input, out, errors, this::context));
            assertTrue(out.toString().isEmpty()); assertFalse(errors.toString().contains("private-secret"));
        }
    }

    @Test void invalidUtf8AndOversizedInputFailWithoutResponses() {
        var out = new ByteArrayOutputStream(); var errors = new ByteArrayOutputStream();
        assertEquals(1, EvalMain.run(new String[]{"--eval-session"}, new ByteArrayInputStream(new byte[]{(byte) 0xc3, 0x28, 10}),
                out, new PrintStream(errors), this::context));
        assertEquals(1, run("x".repeat(1_048_577) + "\n", out, errors, this::context));
        assertEquals(0, out.size());
    }

    @Test void missingFlagAndExecutionFailuresHaveNonzeroExitCodes() {
        var out = new ByteArrayOutputStream(); var errors = new ByteArrayOutputStream();
        assertEquals(2, EvalMain.run(new String[0], InputStream.nullInputStream(), out, new PrintStream(errors),
                () -> { throw new AssertionError("Should not create session"); }));
        assertEquals(1, run("{\"id\":\"1\",\"input\":\"Question\",\"otlp\":{}}\n", out, errors,
                () -> new EvalMain.Context(session(directory, (s, p) -> { throw new com.planpilot.ai.LLMClientException("private-secret"); }),
                        settings -> new EvalTrace(new Exporter(), List.of()))));
        assertFalse(errors.toString().contains("private-secret"));
    }

    @Test void eofClosesSessionWithoutProtocolOutput() {
        var out = new ByteArrayOutputStream(); var errors = new ByteArrayOutputStream();
        assertEquals(0, run("", out, errors, this::context)); assertEquals(0, out.size());
    }

    @Test void modelFailureReportsSafeHttpStatusAndInputNumberWithoutRawContents() {
        for (int status : List.of(400, 401, 403, 429, 500, 502, 503, 504)) {
            var out = new ByteArrayOutputStream(); var errors = new ByteArrayOutputStream();
            assertEquals(1, run("{\"id\":\"secret-input-id\",\"input\":\"private-prompt\",\"otlp\":{}}\n", out, errors,
                    () -> new EvalMain.Context(session(directory, (s, p) -> {
                        throw new com.planpilot.ai.LLMClientException("private-key private-response", status);
                    }), settings -> new EvalTrace(new Exporter(), List.of()))));
            String diagnostic = errors.toString(StandardCharsets.UTF_8);
            assertTrue(diagnostic.contains("input=1; category=gemini_http_" + status));
            assertFalse(diagnostic.contains("private-"));
            assertFalse(diagnostic.contains("secret-input-id"));
            assertEquals(0, out.size());
        }
    }

    @Test void modelFailureCategoriesAreClosedAndNeverEchoNestedExceptionMessages() {
        var cases = java.util.Map.of(
                "Gemini took too long to respond. Please try again shortly.", "gemini_timeout",
                "Unable to communicate with the Gemini API.", "gemini_network_error",
                "Gemini returned invalid JSON.", "gemini_invalid_json",
                "Gemini returned an unsupported evaluation operation.", "gemini_invalid_operation",
                "Gemini returned no text response. Block reason: private-secret", "gemini_empty_response",
                "private-secret", "model_error_unspecified");
        for (var entry : cases.entrySet()) {
            var out = new ByteArrayOutputStream(); var errors = new ByteArrayOutputStream();
            assertEquals(1, run("{\"id\":\"1\",\"input\":\"Question\",\"otlp\":{}}\n", out, errors,
                    () -> new EvalMain.Context(session(directory, (s, p) -> {
                        throw new com.planpilot.ai.LLMClientException(entry.getKey(), new IOException("private-nested-secret"));
                    }), settings -> new EvalTrace(new Exporter(), List.of()))));
            assertTrue(errors.toString().contains("category=" + entry.getValue()));
            assertFalse(errors.toString().contains("private-"));
        }
    }

    @Test void transportCredentialsAreNeverIncludedInModelPrompts() {
        var prompt = new java.util.concurrent.atomic.AtomicReference<String>();
        var out = new ByteArrayOutputStream(); var errors = new ByteArrayOutputStream();
        assertEquals(0, run("{\"id\":\"1\",\"input\":\"List courses\",\"otlp\":{\"OTEL_EXPORTER_OTLP_TRACES_HEADERS\":\"Authorization=Bearer private-otlp-secret\"}}\n",
                out, errors, () -> new EvalMain.Context(session(directory, (s, p) -> {
                    prompt.set(p); return command("state", "{}");
                }), settings -> new EvalTrace(new Exporter(), List.of("private-otlp-secret")))));
        assertFalse(prompt.get().contains("private-otlp-secret"));
        assertFalse(prompt.get().contains("OTEL_EXPORTER"));
        assertFalse(out.toString().contains("private-otlp-secret"));
    }
}
