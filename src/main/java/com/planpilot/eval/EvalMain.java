package com.planpilot.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.planpilot.ai.GeminiLLMClient;

import java.io.*;
import java.nio.charset.StandardCharsets;

/** KUMA's persistent UTF-8 JSON-line protocol. No GUI, menu, prompts or stdout diagnostics. */
public final class EvalMain {
    private static final int LINE_LIMIT = 1_048_576;
    private EvalMain() { }

    public static void main(String[] args) {
        int status = run(args, System.in, System.out, System.err, () -> {
            var c = EvalConfiguration.load();
            var session = new EvalSession(new GeminiLLMClient(c.gemini(), c.modelTimeout(), EvalConfiguration.MODEL_HTTP_ATTEMPTS), c.gemini().getModel(),
                    c.journal(), c.clock(), c.inputTimeout());
            return new Context(session, settings -> EvalTrace.fromSettings(settings, c.gemini().getApiKey()));
        });
        if (status != 0) System.exit(status);
    }

    record Context(EvalSession session, java.util.function.Function<JsonNode, EvalTrace> traces) { }
    @FunctionalInterface interface Factory { Context create() throws Exception; }

    static int run(String[] args, InputStream input, OutputStream output, PrintStream errors, Factory factory) {
        if (args.length != 1 || !args[0].equals("--eval-session")) {
            errors.println("Usage: java -jar my-agent.jar --eval-session"); return 2;
        }
        ObjectMapper json = new ObjectMapper();
        json.enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        int inputNumber = 0;
        try {
            Context context = factory.create();
            try (var session = context.session()) {
                var in = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                        .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)));
                var out = new PrintWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8), true);
                String line;
                while ((line = readLine(in)) != null) {
                    inputNumber++;
                    JsonNode request = json.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(line);
                    if (request == null || !request.isObject() || !request.path("id").isTextual()
                            || request.path("id").asText().isBlank() || !request.path("input").isTextual()
                            || request.path("input").asText().isBlank() || !request.path("otlp").isObject())
                        throw new IllegalArgumentException("Invalid evaluation input envelope.");
                    String answer; boolean exported;
                    try (EvalTrace trace = context.traces().apply(request.path("otlp"))) {
                        answer = trace.safe(session.answer(request.path("input").asText(), trace));
                        exported = trace.delivered();
                    }
                    if (!exported) errors.println("Trace export not confirmed; returning the actual application answer.");
                    String response = json.createObjectNode().put("id", request.path("id").asText())
                            .put("output", answer).put("telemetry_export_ok", exported).toString();
                    if (response.getBytes(StandardCharsets.UTF_8).length > LINE_LIMIT) throw new IllegalStateException("Response exceeds transport limit.");
                    out.println(response);
                    if (out.checkError()) throw new IOException("Response pipe closed.");
                }
            }
            return 0;
        } catch (Exception error) {
            // Raw exceptions may contain model prompts, provider bodies or OTLP credentials.
            errors.println("Evaluation failed (" + error.getClass().getSimpleName()
                    + "; input=" + inputNumber + "; category=" + failureCategory(error)
                    + "). Credentials and response bodies are omitted.");
            return 1;
        }
    }

    /** Closed diagnostics: never echo arbitrary model text, exception messages or causes. */
    private static String failureCategory(Exception error) {
        if (error instanceof com.planpilot.ai.LLMClientException model) {
            if (model.getHttpStatus() != null) return "gemini_http_" + model.getHttpStatus();
            String message = model.getMessage();
            if ("Gemini took too long to respond. Please try again shortly.".equals(message)) return "gemini_timeout";
            if ("Unable to communicate with the Gemini API.".equals(message)) return "gemini_network_error";
            if ("Gemini request was interrupted.".equals(message)) return "gemini_interrupted";
            if ("Gemini returned invalid JSON.".equals(message)
                    || "Gemini returned an invalid evaluation operation.".equals(message)) return "gemini_invalid_json";
            if ("Gemini returned an unsupported evaluation operation.".equals(message)) return "gemini_invalid_operation";
            if (message != null && (message.equals("Gemini returned no text response.")
                    || message.startsWith("Gemini returned no text response. Block reason: "))) return "gemini_empty_response";
            return "model_error_unspecified";
        }
        return "execution_or_protocol_error";
    }

    private static String readLine(Reader reader) throws IOException {
        StringBuilder line = new StringBuilder();
        int c;
        while ((c = reader.read()) != -1) {
            if (c == '\n') return line.toString();
            if (line.length() >= LINE_LIMIT) throw new IOException("Input exceeds transport limit.");
            line.append((char) c);
        }
        if (!line.isEmpty()) throw new IOException("Expected a newline-terminated input.");
        return null;
    }
}
