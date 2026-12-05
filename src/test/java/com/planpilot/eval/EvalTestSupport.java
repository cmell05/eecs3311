package com.planpilot.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.planpilot.ai.LLMClient;
import com.planpilot.config.PlanPilotApplicationFactory;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;

import java.nio.file.Path;
import java.time.*;
import java.util.*;

final class EvalTestSupport {
    static final ObjectMapper JSON = new ObjectMapper();
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-03T14:00:00Z"), ZoneOffset.UTC);
    static JsonNode node(String json) {
        try { return JSON.readTree(json); } catch (Exception e) { throw new AssertionError(e); }
    }
    static EvalToolRegistry registry(Path dir) {
        return new EvalToolRegistry(PlanPilotApplicationFactory.create(dir.resolve("state.json"), CLOCK,
                (system, prompt) -> { throw new AssertionError("Unexpected model call"); }).controller());
    }
    static EvalSession session(Path dir, LLMClient client) {
        return new EvalSession(client, "test-model", dir.resolve("state.json"), CLOCK, Duration.ofSeconds(5));
    }
    static String command(String operation, String arguments) {
        return "{\"operation\":\"" + operation + "\",\"arguments\":" + arguments + "}";
    }
    static final class Exporter implements SpanExporter {
        final List<SpanData> spans = Collections.synchronizedList(new ArrayList<>());
        boolean success = true;
        public CompletableResultCode export(Collection<SpanData> batch) {
            spans.addAll(batch); return success ? CompletableResultCode.ofSuccess() : CompletableResultCode.ofFailure();
        }
        public CompletableResultCode flush() { return CompletableResultCode.ofSuccess(); }
        public CompletableResultCode shutdown() { return CompletableResultCode.ofSuccess(); }
    }
}
