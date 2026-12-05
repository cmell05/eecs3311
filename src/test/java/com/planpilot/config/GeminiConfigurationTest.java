package com.planpilot.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GeminiConfigurationTest {
    @org.junit.jupiter.api.Test
    void modelSelectionPreservesDefaultAndRejectsUrlsOrPaths() {
        org.junit.jupiter.api.Assertions.assertEquals("gemini-3.5-flash-lite", GeminiConfiguration.fromValues("test-key", null).getModel());
        org.junit.jupiter.api.Assertions.assertEquals("gemini-test", GeminiConfiguration.fromValues("test-key", null, "gemini-test").getModel());
        for (String bad : java.util.List.of("https://attacker.invalid", "../secret", "models/test", "bad model"))
            org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                    () -> GeminiConfiguration.fromValues("test-key", null, bad));
    }
    @Test
    void processEnvironmentTakesPrecedenceOverDotenv() {
        GeminiConfiguration configuration = GeminiConfiguration.fromValues(
                "environment-key", "dotenv-key");

        assertEquals("environment-key", configuration.getApiKey());
    }

    @Test
    void usesDotenvValueWhenProcessEnvironmentIsAbsent() {
        GeminiConfiguration configuration = GeminiConfiguration.fromValues(
                null, "dotenv-key");

        assertEquals("dotenv-key", configuration.getApiKey());
    }

    @Test
    void rejectsMissingAndPlaceholderKeys() {
        assertThrows(IllegalStateException.class,
                () -> GeminiConfiguration.fromValues(null, null));
        assertThrows(IllegalStateException.class,
                () -> GeminiConfiguration.fromValues(
                        null, "YOUR_LOCAL_GEMINI_API_KEY"));
    }

    @Test
    void stringRepresentationNeverExposesKey() {
        GeminiConfiguration configuration = GeminiConfiguration.fromValues(
                "secret-value", null);

        assertFalse(configuration.toString().contains("secret-value"));
    }
}
