package com.planpilot.eval;

import com.fasterxml.jackson.databind.JsonNode;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** One input owns one exporter. No global provider or model credential is registered. */
public final class EvalTrace implements AutoCloseable {
    private final SdkTracerProvider provider;
    private final List<CompletableResultCode> deliveries = new ArrayList<>();
    private final List<String> secrets;

    EvalTrace(SpanExporter exporter, List<String> secrets) {
        this.secrets = List.copyOf(secrets);
        var builder = SdkTracerProvider.builder();
        if (exporter != null) builder.addSpanProcessor(SimpleSpanProcessor.create(new SpanExporter() {
            public CompletableResultCode export(Collection<SpanData> spans) {
                var result = exporter.export(spans);
                deliveries.add(result);
                return result;
            }
            public CompletableResultCode flush() { return exporter.flush(); }
            public CompletableResultCode shutdown() { return exporter.shutdown(); }
        }));
        provider = builder.build();
    }

    public static EvalTrace fromSettings(JsonNode settings, String modelKey) {
        var secrets = new ArrayList<String>();
        if (modelKey != null && !modelKey.isBlank()) secrets.add(modelKey);
        try {
            String protocol = settings.path("OTEL_EXPORTER_OTLP_TRACES_PROTOCOL").asText();
            String authorization = settings.path("OTEL_EXPORTER_OTLP_TRACES_HEADERS").asText();
            URI endpoint = URI.create(settings.path("OTEL_EXPORTER_OTLP_TRACES_ENDPOINT").asText());
            if (!protocol.equals("http/protobuf") || !authorization.startsWith("Authorization=Bearer "))
                throw new IllegalArgumentException();
            String host = endpoint.getHost();
            if (!("127.0.0.1".equals(host) || "localhost".equals(host) || "[::1]".equals(host))
                    || !("http".equals(endpoint.getScheme()) || "https".equals(endpoint.getScheme()))
                    || endpoint.getUserInfo() != null) throw new IllegalArgumentException();
            String bearer = authorization.substring("Authorization=".length());
            secrets.add(bearer); secrets.add(bearer.substring("Bearer ".length()));
            return new EvalTrace(OtlpHttpSpanExporter.builder().setEndpoint(endpoint.toString())
                    .addHeader("Authorization", bearer).setTimeout(Duration.ofSeconds(3)).build(), secrets);
        } catch (RuntimeException invalid) {
            System.err.println("Trace settings unavailable or unsupported; capture is not confirmed.");
            return new EvalTrace(null, secrets);
        }
    }

    String safe(String text) {
        String result = text == null ? "" : text;
        for (String secret : secrets) if (!secret.isEmpty()) result = result.replace(secret, "[REDACTED]");
        return result;
    }

    <T> T observe(String operation, String name, String arguments, Supplier<T> call,
                  java.util.function.Function<T, String> resultText) {
        Span span = provider.get("com.planpilot.eval").spanBuilder(name).startSpan();
        span.setAttribute("gen_ai.operation.name", operation);
        if (operation.equals("execute_tool")) {
            span.setAttribute("gen_ai.tool.name", name);
            span.setAttribute("gen_ai.tool.call.arguments", safe(arguments));
        }
        try (Scope ignored = span.makeCurrent()) {
            T result = call.get();
            if (operation.equals("execute_tool")) span.setAttribute("gen_ai.tool.call.result", safe(resultText.apply(result)));
            span.setStatus(StatusCode.OK);
            return result;
        } catch (RuntimeException error) {
            span.setAttribute("error.type", error.getClass().getSimpleName());
            span.setStatus(StatusCode.ERROR, safe(error.getMessage()));
            if (operation.equals("execute_tool"))
                span.setAttribute("gen_ai.tool.call.result", safe("Error: " + error.getMessage()));
            throw error;
        } finally { span.end(); }
    }

    Span modelSpan(String model, String input) {
        Span span = provider.get("com.planpilot.eval").spanBuilder("chat " + safe(model)).startSpan();
        span.setAttribute("gen_ai.operation.name", "chat");
        span.setAttribute("gen_ai.provider.name", "gcp.gemini");
        span.setAttribute("gen_ai.request.model", safe(model));
        span.setAttribute("gen_ai.input.messages", safe(input));
        return span;
    }

    public boolean delivered() {
        boolean flushed = provider.forceFlush().join(4, TimeUnit.SECONDS).isSuccess();
        return flushed && !deliveries.isEmpty()
                && CompletableResultCode.ofAll(deliveries).join(4, TimeUnit.SECONDS).isSuccess();
    }

    @Override public void close() { provider.close(); }
}
