package com.planpilot.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.planpilot.config.GeminiConfiguration;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Objects;

public final class GeminiLLMClient implements LLMClient {
    public static final String MODEL = "gemini-3.5-flash-lite";
    static final URI ENDPOINT = URI.create(
            "https://generativelanguage.googleapis.com/v1beta/models/"
                    + MODEL + ":generateContent");

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(45);

    private final String apiKey;
    private final Sleeper sleeper;
    private final Transport transport;
    private final ObjectMapper objectMapper;
    private URI endpoint = ENDPOINT;
    private Duration requestTimeout = REQUEST_TIMEOUT;
    private int maxAttempts = 3;
    private boolean retryTimeouts;

    public GeminiLLMClient(GeminiConfiguration configuration) {
        this(configuration.getApiKey(), defaultTransport(), new ObjectMapper());
        endpoint = modelEndpoint(configuration);
    }

    /** Evaluation can bound requests without changing the normal application's retry policy. */
    public GeminiLLMClient(GeminiConfiguration configuration, Duration timeout, int attempts) {
        this(configuration, timeout, attempts, defaultTransport(), new ObjectMapper());
    }

    GeminiLLMClient(GeminiConfiguration configuration, Duration timeout, int attempts,
                    Transport transport, ObjectMapper mapper) {
        this(configuration.getApiKey(), transport, mapper);
        if (timeout == null || timeout.isZero() || timeout.isNegative() || attempts < 1 || attempts > 3)
            throw new IllegalArgumentException("Invalid Gemini request policy.");
        endpoint = modelEndpoint(configuration);
        retryTimeouts = true;
        requestTimeout = timeout;
        maxAttempts = attempts;
    }

    private static URI modelEndpoint(GeminiConfiguration configuration) {
        return URI.create("https://generativelanguage.googleapis.com/v1beta/models/"
                + configuration.getModel() + ":generateContent");
    }

    GeminiLLMClient(
            String apiKey, Transport transport, ObjectMapper objectMapper) {
        this(apiKey, transport, objectMapper, Thread::sleep);
    }

    GeminiLLMClient(String apiKey, Transport transport, ObjectMapper objectMapper, Sleeper sleeper) {
        this.sleeper = Objects.requireNonNull(sleeper);
        this.apiKey = requireText(apiKey, "Gemini API key");
        this.transport = Objects.requireNonNull(
                transport, "Transport cannot be null.");
        this.objectMapper = Objects.requireNonNull(
                objectMapper, "Object mapper cannot be null.");
    }

    @Override
    public String generateText(String systemInstruction, String userPrompt) {
        return generate(systemInstruction, userPrompt, null);
    }

    @Override
    public String generateJson(String systemInstruction, String userPrompt,
                               java.util.Map<String, Object> schema) {
        return generate(systemInstruction, userPrompt, Objects.requireNonNull(schema, "Response schema cannot be null."));
    }

    private String generate(String systemInstruction, String userPrompt,
                            java.util.Map<String, Object> schema) {
        requireText(systemInstruction, "System instruction");
        requireText(userPrompt, "User prompt");
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(requestTimeout)
                .header("Content-Type", "application/json")
                .header("x-goog-api-key", apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(
                        createRequestBody(systemInstruction, userPrompt, schema)))
                .build();

        try {
            TransportResponse response;
            for (int attempt = 1; ; attempt++) {
                try {
                    response = transport.send(request);
                    if (!isTransient(response.statusCode())) break;
                    if (attempt >= maxAttempts) {
                        throw new LLMClientException("Gemini is temporarily unavailable. Please try again shortly.", response.statusCode());
                    }
                } catch (HttpTimeoutException timeout) {
                    if (!retryTimeouts || attempt >= maxAttempts) throw timeout;
                }
                sleeper.sleep(500L * attempt);
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw apiFailure(response);
            }
            return extractText(response.body());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new LLMClientException("Gemini request was interrupted.", exception);
        } catch (HttpTimeoutException exception) {
            throw new LLMClientException("Gemini took too long to respond. Please try again shortly.", exception);
        } catch (IOException exception) {
            throw new LLMClientException(
                    "Unable to communicate with the Gemini API.", exception);
        }
    }

    String createRequestBody(
            String systemInstruction, String userPrompt) {
        return createRequestBody(systemInstruction, userPrompt, null);
    }

    private String createRequestBody(String systemInstruction, String userPrompt,
                                     java.util.Map<String, Object> schema) {
        ObjectNode root = objectMapper.createObjectNode();
        root.putObject("system_instruction")
                .putArray("parts")
                .addObject()
                .put("text", systemInstruction);
        root.putArray("contents")
                .addObject()
                .put("role", "user")
                .putArray("parts")
                .addObject()
                .put("text", userPrompt);
        ObjectNode generationConfig = root.putObject("generationConfig");
        generationConfig.put("temperature", 0.2);
        generationConfig.put("maxOutputTokens", 2048);
        if (schema != null) {
            generationConfig.put("responseMimeType", "application/json");
            generationConfig.set("responseJsonSchema", objectMapper.valueToTree(schema));
        }
        try {
            return objectMapper.writeValueAsString(root);
        } catch (JsonProcessingException exception) {
            throw new LLMClientException(
                    "Unable to create the Gemini request.", exception);
        }
    }

    private String extractText(String responseBody) {
        try {
            JsonNode root = objectMapper.readTree(responseBody);
            JsonNode parts = root.path("candidates")
                    .path(0)
                    .path("content")
                    .path("parts");
            StringBuilder text = new StringBuilder();
            if (parts.isArray()) {
                for (JsonNode part : parts) {
                    if (!part.path("thought").asBoolean(false)
                            && part.hasNonNull("text")) {
                        text.append(part.get("text").asText());
                    }
                }
            }
            String result = text.toString().trim();
            if (result.isEmpty()) {
                String blockReason = root.path("promptFeedback")
                        .path("blockReason")
                        .asText("");
                String suffix = blockReason.isBlank()
                        ? ""
                        : " Block reason: " + blockReason + ".";
                throw new LLMClientException(
                        "Gemini returned no text response." + suffix);
            }
            return result;
        } catch (JsonProcessingException exception) {
            throw new LLMClientException(
                    "Gemini returned invalid JSON.", exception);
        }
    }

    private LLMClientException apiFailure(TransportResponse response) {
        return new LLMClientException("Gemini request failed with HTTP "
                + response.statusCode() + ". Please check your configuration or try again later.", response.statusCode());
    }

    private static Transport defaultTransport() {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        return request -> {
            HttpResponse<String> response = httpClient.send(
                    request, HttpResponse.BodyHandlers.ofString());
            return new TransportResponse(response.statusCode(), response.body());
        };
    }

    private static String requireText(String value, String fieldName) {
        Objects.requireNonNull(value, fieldName + " cannot be null.");
        if (value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " cannot be blank.");
        }
        return value.trim();
    }

    private static boolean isTransient(int status) {
        return status == 429 || status == 500 || status == 502 || status == 503 || status == 504;
    }

    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    @FunctionalInterface
    interface Transport {
        TransportResponse send(HttpRequest request)
                throws IOException, InterruptedException;
    }

    record TransportResponse(int statusCode, String body) {
        TransportResponse {
            Objects.requireNonNull(body, "Response body cannot be null.");
        }
    }
}
