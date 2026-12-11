package com.planpilot.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.net.http.HttpRequest;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeminiLLMClientTest {
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory;

    private com.planpilot.config.GeminiConfiguration evaluationConfiguration() throws Exception {
        var method = com.planpilot.config.GeminiConfiguration.class.getDeclaredMethod("fromValues", String.class, String.class);
        method.setAccessible(true);
        return (com.planpilot.config.GeminiConfiguration) method.invoke(null, "test-key", null);
    }

    @Test void evaluationRecoversFrom503BeforeProposingAndConfirmsOnlyOnce() throws Exception {
        verifyProposalAfterTransientFailure(false);
    }

    @Test void evaluationRecoversFromTimeoutBeforeProposingAndConfirmsOnlyOnce() throws Exception {
        verifyProposalAfterTransientFailure(true);
    }

    private void verifyProposalAfterTransientFailure(boolean timedOut) throws Exception {
        assertEquals(3, com.planpilot.eval.EvalConfiguration.MODEL_HTTP_ATTEMPTS);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var first = new AtomicReference<HttpRequest>();
        var client = new GeminiLLMClient(evaluationConfiguration(), java.time.Duration.ofSeconds(15),
                com.planpilot.eval.EvalConfiguration.MODEL_HTTP_ATTEMPTS, request -> {
            if (first.get() == null) first.set(request);
            org.junit.jupiter.api.Assertions.assertSame(first.get(), request, "HTTP retry must reuse the original model request");
            if (calls.incrementAndGet() == 1) {
                if (timedOut) throw new java.net.http.HttpTimeoutException("private transport detail");
                return new GeminiLLMClient.TransportResponse(503, "private provider body");
            }
            String reply = "{\"operation\":\"add_course\",\"arguments\":{\"code\":\"MATH201\",\"name\":\"Mathematics\"}}";
            return new GeminiLLMClient.TransportResponse(200,
                    "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":" + new ObjectMapper().writeValueAsString(reply) + "}]}}]}");
        }, new ObjectMapper());
        try (var session = new com.planpilot.eval.EvalSession(client, "test-model", directory.resolve("state.json"),
                java.time.Clock.fixed(java.time.Instant.parse("2026-12-03T14:00:00Z"), java.time.ZoneOffset.UTC), java.time.Duration.ofSeconds(5));
             var trace = com.planpilot.eval.EvalTrace.fromSettings(new ObjectMapper().createObjectNode(), "test-key")) {
            assertTrue(session.answer("Create MATH201 Mathematics", trace).contains("Nothing has been applied"));
            JsonNode result = objectMapper.readTree(session.answer("confirm", trace));
            assertEquals(1, result.path("state").path("courses").size());
            assertTrue(session.answer("confirm", trace).contains("no pending action"));
            assertEquals(2, calls.get(), "Confirmation must not replay the model call or course creation");
        }
    }

    @Test void evaluationTransientRetriesStopAfterThreeAttemptsAndRetainFinalStatus() throws Exception {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var client = new GeminiLLMClient(evaluationConfiguration(), java.time.Duration.ofSeconds(15),
                com.planpilot.eval.EvalConfiguration.MODEL_HTTP_ATTEMPTS, request -> {
            calls.incrementAndGet(); return new GeminiLLMClient.TransportResponse(503, "private provider body");
        }, new ObjectMapper());
        var failure = assertThrows(LLMClientException.class, () -> client.generateText("system", "prompt"));
        assertEquals(3, calls.get());
        assertEquals(503, failure.getHttpStatus());
        assertFalse(failure.getMessage().contains("private provider body"));
    }

    @Test void evaluationTimeoutRetriesStopAfterThreeAttempts() throws Exception {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var client = new GeminiLLMClient(evaluationConfiguration(), java.time.Duration.ofSeconds(15),
                com.planpilot.eval.EvalConfiguration.MODEL_HTTP_ATTEMPTS, request -> {
            calls.incrementAndGet();
            throw new java.net.http.HttpTimeoutException("private transport detail");
        }, objectMapper);
        var failure = assertThrows(LLMClientException.class, () -> client.generateText("system", "prompt"));
        assertEquals(3, calls.get());
        assertEquals("Gemini took too long to respond. Please try again shortly.", failure.getMessage());
    }

    @Test void evaluationDoesNotRetryPermanentHttpFailures() throws Exception {
        for (int status : new int[]{400, 401, 403}) {
            var calls = new java.util.concurrent.atomic.AtomicInteger();
            var client = new GeminiLLMClient(evaluationConfiguration(), java.time.Duration.ofSeconds(15),
                    com.planpilot.eval.EvalConfiguration.MODEL_HTTP_ATTEMPTS, request -> {
                calls.incrementAndGet(); return new GeminiLLMClient.TransportResponse(status, "private body");
            }, new ObjectMapper());
            var failure = assertThrows(LLMClientException.class, () -> client.generateText("system", "prompt"));
            assertEquals(1, calls.get()); assertEquals(status, failure.getHttpStatus());
        }
    }

    @org.junit.jupiter.api.Test void evaluationPolicyUsesConfiguredModelTimeoutAndOneActualHttpAttempt() throws Exception {
        var method = com.planpilot.config.GeminiConfiguration.class.getDeclaredMethod("fromValues", String.class, String.class, String.class);
        method.setAccessible(true);
        var config = (com.planpilot.config.GeminiConfiguration) method.invoke(null, "test-key", null, "gemini-test");
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var client = new GeminiLLMClient(config, java.time.Duration.ofSeconds(15), 1, request -> {
            calls.incrementAndGet();
            assertTrue(request.uri().getPath().endsWith("gemini-test:generateContent"));
            assertEquals(java.time.Duration.ofSeconds(15), request.timeout().orElseThrow());
            return new GeminiLLMClient.TransportResponse(503, "{}");
        }, new ObjectMapper());
        assertThrows(LLMClientException.class, () -> client.generateText("system", "prompt"));
        assertEquals(1, calls.get());
    }
    @org.junit.jupiter.api.Test void rejectsInvalidEvaluationRequestPoliciesWithoutCallingProvider() throws Exception {
        var method = com.planpilot.config.GeminiConfiguration.class.getDeclaredMethod("fromValues", String.class, String.class);
        method.setAccessible(true);
        var config = (com.planpilot.config.GeminiConfiguration) method.invoke(null, "test-key", null);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new GeminiLLMClient(config, java.time.Duration.ZERO, 1));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new GeminiLLMClient(config, java.time.Duration.ofSeconds(15), 0));
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> new GeminiLLMClient(config, java.time.Duration.ofSeconds(15), 1));
    }
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test void structuredRequestsSendJsonMimeTypeAndSchemaWhilePlainTextRemainsUnchanged() throws Exception {
        AtomicReference<String> encodedRequest = new AtomicReference<>();
        ObjectMapper recorder = new ObjectMapper() {
            @Override public String writeValueAsString(Object value) throws com.fasterxml.jackson.core.JsonProcessingException {
                String json = super.writeValueAsString(value);
                encodedRequest.set(json);
                return json;
            }
        };
        var client = new GeminiLLMClient("test-key", request ->
                new GeminiLLMClient.TransportResponse(200,
                        "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"{}\"}]}}]}"), recorder);
        client.generateText("Explain the schedule", "Facts");
        assertFalse(objectMapper.readTree(encodedRequest.get()).path("generationConfig").has("responseMimeType"));
        var schema = java.util.Map.<String, Object>of("type", "object", "properties",
                java.util.Map.of("rationale", java.util.Map.of("type", "string")), "required", java.util.List.of("rationale"));
        assertEquals("{}", client.generateJson("Return JSON", "Facts", schema));
        var config = objectMapper.readTree(encodedRequest.get()).path("generationConfig");
        assertEquals("application/json", config.path("responseMimeType").asText());
        assertEquals(objectMapper.valueToTree(schema), config.path("responseJsonSchema"));
        assertFalse(config.has("responseSchema"));
    }

    @Test
    void sendsConfiguredModelRequestAndExtractsText() throws Exception {
        AtomicReference<HttpRequest> capturedRequest = new AtomicReference<>();
        GeminiLLMClient client = new GeminiLLMClient(
                "test-key",
                request -> {
                    capturedRequest.set(request);
                    return new GeminiLLMClient.TransportResponse(
                            200,
                            "{\"candidates\":[{\"content\":{\"parts\":["
                                    + "{\"text\":\"PLANPILOT_\"},"
                                    + "{\"thought\":true,\"text\":\"hidden\"},"
                                    + "{\"text\":\"OK\"}]}}]}");
                },
                objectMapper);

        String response = client.generateText(
                "Be concise.", "Reply with PLANPILOT_OK.");

        assertEquals("PLANPILOT_OK", response);
        assertEquals(GeminiLLMClient.ENDPOINT, capturedRequest.get().uri());
        assertEquals("test-key", capturedRequest.get().headers()
                .firstValue("x-goog-api-key").orElseThrow());
        assertFalse(capturedRequest.get().uri().toString().contains("test-key"));
    }

    @Test
    void createsStructuredJsonWithoutManualEscaping() throws Exception {
        GeminiLLMClient client = new GeminiLLMClient(
                "test-key",
                request -> new GeminiLLMClient.TransportResponse(200, "{}"),
                objectMapper);

        JsonNode body = objectMapper.readTree(client.createRequestBody(
                "System \"instruction\"", "Line one\nLine two"));

        assertEquals("System \"instruction\"", body
                .path("system_instruction").path("parts").path(0).path("text")
                .asText());
        assertEquals("Line one\nLine two", body
                .path("contents").path(0).path("parts").path(0).path("text")
                .asText());
    }

    @Test
    void reportsHttpErrorsWithoutExposingApiKey() {
        LLMClient client = new GeminiLLMClient(
                "secret-test-key",
                request -> new GeminiLLMClient.TransportResponse(
                        429, "{\"error\":{\"message\":\"Rate limit exceeded\"}}"),
                objectMapper);

        LLMClientException exception = assertThrows(
                LLMClientException.class,
                () -> client.generateText("System", "Prompt"));

        assertTrue(exception.getMessage().contains("temporarily unavailable"));
        assertEquals(429, exception.getHttpStatus());
        assertFalse(exception.getMessage().contains("secret-test-key"));
    }

    @Test
    void retriesTransientStatusesWithBoundedBackoff() {
        for (int status : new int[]{429, 500, 502, 503, 504}) {
            java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
            java.util.List<Long> waits = new java.util.ArrayList<>();
            GeminiLLMClient client = new GeminiLLMClient("test-key", request -> {
                calls.incrementAndGet();
                return new GeminiLLMClient.TransportResponse(status, "{}");
            }, objectMapper, waits::add);
            var failure = assertThrows(LLMClientException.class,
                    () -> client.generateText("system", "prompt"));
            assertTrue(failure.getMessage().contains("temporarily unavailable"));
            assertEquals(status, failure.getHttpStatus());
            assertEquals(3, calls.get());
            assertEquals(java.util.List.of(500L, 1000L), waits);
        }
    }

    @Test
    void succeedsAfterTransientFailureAndPreservesInterruption() {
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        GeminiLLMClient client = new GeminiLLMClient("test-key", request ->
                new GeminiLLMClient.TransportResponse(calls.getAndIncrement() == 0 ? 503 : 200,
                        "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"ok\"}]}}]}"),
                objectMapper, millis -> {});
        assertEquals("ok", client.generateText("system", "prompt"));
        assertEquals(2, calls.get());
        GeminiLLMClient interrupted = new GeminiLLMClient("test-key", request ->
                new GeminiLLMClient.TransportResponse(503, "{}"), objectMapper,
                millis -> { throw new InterruptedException(); });
        try {
            assertThrows(LLMClientException.class, () -> interrupted.generateText("system", "prompt"));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally { Thread.interrupted(); }
    }

    @Test
    void doesNotRetryPermanentErrorsOrEchoServerContent() {
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        GeminiLLMClient client = new GeminiLLMClient("secret-test-key", request -> {
            calls.incrementAndGet();
            return new GeminiLLMClient.TransportResponse(401,
                    "{\"error\":{\"message\":\"secret-test-key sensitive request\"}}");
        }, objectMapper, millis -> { throw new AssertionError("Must not back off for 401"); });
        var failure = assertThrows(LLMClientException.class,
                () -> client.generateText("system", "sensitive request"));
        assertEquals(1, calls.get());
        assertEquals(401, failure.getHttpStatus());
        assertFalse(failure.getMessage().contains("secret-test-key"));
        assertFalse(failure.getMessage().contains("sensitive request"));
    }

    @Test
    void rejectsBlockedOrMalformedResponses() {
        LLMClient blockedClient = new GeminiLLMClient(
                "test-key",
                request -> new GeminiLLMClient.TransportResponse(
                        200,
                        "{\"promptFeedback\":{\"blockReason\":\"SAFETY\"}}"),
                objectMapper);
        LLMClient malformedClient = new GeminiLLMClient(
                "test-key",
                request -> new GeminiLLMClient.TransportResponse(200, "not-json"),
                objectMapper);

        LLMClientException blocked = assertThrows(
                LLMClientException.class,
                () -> blockedClient.generateText("System", "Prompt"));
        assertTrue(blocked.getMessage().contains("SAFETY"));
        assertThrows(LLMClientException.class,
                () -> malformedClient.generateText("System", "Prompt"));
    }

    @Test
    void fakeClientSupportsOfflineConsumerTests() {
        LLMClient client = new FakeLLMClient("fake response");

        String response = client.generateText("system", "prompt");

        assertEquals("fake response", response);
        FakeLLMClient fake = (FakeLLMClient) client;
        assertEquals("system", fake.getSystemInstruction());
        assertEquals("prompt", fake.getUserPrompt());
    }
    @Test void timeoutIsReportedClearlyWithoutEchoingRequestDetails() {
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        var client = new GeminiLLMClient("secret-test-key", request -> {
            calls.incrementAndGet();
            throw new java.net.http.HttpTimeoutException("sensitive request contents");
        }, objectMapper, millis -> { throw new AssertionError("Do not retry a timeout indefinitely"); });
        var failure = assertThrows(LLMClientException.class, () -> client.generateText("system", "private input"));
        assertEquals("Gemini took too long to respond. Please try again shortly.", failure.getMessage());
        assertEquals(1, calls.get());
        assertFalse(failure.getMessage().contains("secret-test-key"));
        assertFalse(failure.getMessage().contains("sensitive request"));
    }

}
