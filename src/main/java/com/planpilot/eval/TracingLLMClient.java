package com.planpilot.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.planpilot.ai.LLMClient;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Observes actual delegate inputs and outputs; never creates synthetic model answers or token counts. */
public final class TracingLLMClient implements LLMClient {
    private final LLMClient delegate;
    private final String model;
    private final ThreadLocal<EvalTrace> current = new ThreadLocal<>();
    private final ObjectMapper json = new ObjectMapper();

    public TracingLLMClient(LLMClient delegate, String model) {
        this.delegate = Objects.requireNonNull(delegate); this.model = Objects.requireNonNull(model);
    }

    void bind(EvalTrace trace) { current.set(trace); }
    void unbind() { current.remove(); }

    @Override public String generateText(String system, String prompt) { return call(system, prompt, null); }
    @Override public String generateJson(String system, String prompt, Map<String, Object> schema) {
        return call(system, prompt, Objects.requireNonNull(schema));
    }

    private String call(String system, String prompt, Map<String, Object> schema) {
        EvalTrace trace = Objects.requireNonNull(current.get(), "Model call outside evaluation input.");
        String input = encode(List.of(Map.of("role", "system", "content", system),
                Map.of("role", "user", "content", prompt)));
        var span = trace.modelSpan(model, input);
        if (schema != null) span.setAttribute("planpilot.response.schema", trace.safe(encode(schema)));
        try (Scope ignored = span.makeCurrent()) {
            String reply = schema == null ? delegate.generateText(system, prompt) : delegate.generateJson(system, prompt, schema);
            span.setAttribute("gen_ai.output.messages", trace.safe(encode(List.of(Map.of("role", "assistant", "content", reply)))));
            span.setStatus(StatusCode.OK);
            return reply;
        } catch (RuntimeException failure) {
            span.setAttribute("error.type", failure.getClass().getSimpleName());
            span.setStatus(StatusCode.ERROR, trace.safe(failure.getMessage()));
            throw failure;
        } finally { span.end(); }
    }

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException("Cannot encode model observation.", e); }
    }
}
