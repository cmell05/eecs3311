package com.planpilot.eval;

import com.planpilot.config.GeminiConfiguration;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;

/** Environment-only configuration. Model prompts cannot select paths, endpoints or credentials. */
public record EvalConfiguration(GeminiConfiguration gemini, Clock clock, Path journal,
                                Duration modelTimeout, Duration inputTimeout) {
    /** One initial HTTP attempt plus two bounded retries for HTTP timeouts and transient status codes. */
    public static final int MODEL_HTTP_ATTEMPTS = 3;

    public static EvalConfiguration load() throws java.io.IOException {
        var gemini = GeminiConfiguration.load();
        Path root;
        if (Files.isDirectory(Path.of("/workspace"))) {
            root = Path.of("/workspace/state"); Files.createDirectories(root);
            root = Files.createTempDirectory(root, "case-");
        } else root = Files.createTempDirectory("planpilot-eval-");
        return new EvalConfiguration(gemini, Clock.systemDefaultZone(), root.resolve("progress.json"),
                Duration.ofSeconds(15), Duration.ofSeconds(90));
    }
}
