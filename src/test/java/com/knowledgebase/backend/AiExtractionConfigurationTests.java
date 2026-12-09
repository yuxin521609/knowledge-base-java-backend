package com.knowledgebase.backend;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class AiExtractionConfigurationTests {

    @Test
    void readsAiKeyFromSpringConfiguration() {
        MockEnvironment environment = new MockEnvironment();
        AiExtraction extraction = new AiExtraction(environment);

        assertFalse(extraction.configured());
        environment.setProperty("AI_API_KEY", "test-key");
        assertTrue(extraction.configured());
    }
}
