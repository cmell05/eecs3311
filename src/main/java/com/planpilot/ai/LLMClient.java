package com.planpilot.ai;

public interface LLMClient {
    String generateText(String systemInstruction, String userPrompt);

    /** Providers may enforce the schema; consumers must still validate the returned data. */
    default String generateJson(String systemInstruction, String userPrompt,
                                java.util.Map<String, Object> schema) {
        return generateText(systemInstruction, userPrompt);
    }
}
