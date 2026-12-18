package com.finvault.ai;

/**
 * Modular AI provider interface (Dependency Inversion Principle).
 */
public interface InsightProvider {
    String providerName();
    String answer(String systemPrompt, String userQuestion);
}
