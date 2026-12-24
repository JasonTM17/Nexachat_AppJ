package com.nexachat.summary.llm.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
public class LlmPropertiesTest {

    @Test
    public void defaultConfigurationStaysDisabledWithoutAnOperatorKey() {
        LlmProperties properties = new LlmProperties();

        assertThat(properties.isEnabled()).isFalse();
        assertThat(properties.hasApiKey()).isFalse();
        assertThat(properties.isUsable()).isFalse();
    }

    @Test
    public void apiKeyCannotBeSerializedOrIncludedInTheDefaultObjectDescription() throws Exception {
        LlmProperties properties = configured("https://api.example.com");

        assertThat(new ObjectMapper().writeValueAsString(properties)).doesNotContain("test-only-key", "apiKey");
        assertThat(properties.toString()).doesNotContain("test-only-key");
    }

    @Test
    public void buildsCompatibleEndpointAndRejectsCredentialOrPlainRemoteUrls() {
        LlmProperties properties = configured("https://api.example.com/v1/");
        assertThat(properties.endpoint()).hasToString("https://api.example.com/v1/chat/completions");
        assertThat(properties.isUsable()).isTrue();

        properties.setBaseUrl("http://api.example.com");
        assertThat(properties.isUsable()).isFalse();
        properties.setBaseUrl("https://user:pass@api.example.com");
        assertThat(properties.isUsable()).isFalse();
        properties.setBaseUrl("https://api.example.com?key=private");
        assertThat(properties.isUsable()).isFalse();
    }

    @Test
    public void permitsPlainHttpOnlyForLoopbackFakeServers() {
        LlmProperties properties = configured("http://127.0.0.1:54321");

        assertThat(properties.endpoint()).hasToString("http://127.0.0.1:54321/chat/completions");
        assertThat(properties.isUsable()).isTrue();
    }

    @Test
    public void configuresLocalServerModelForOllamaOrVllm() {
        LlmProperties properties = new LlmProperties();
        properties.setLocalEnabled(true);
        properties.setLocalBaseUrl("http://host.docker.internal:11434/v1");
        properties.setLocalModel("qwen2.5:3b");
        properties.setLocalApiKey("local-ollama");

        assertThat(properties.isLocalUsable()).isTrue();
        assertThat(properties.hasAnyLlm()).isTrue();
        assertThat(properties.localEndpoint()).hasToString("http://host.docker.internal:11434/v1/chat/completions");
        assertThat(properties.toString()).doesNotContain("local-ollama");
    }

    private static LlmProperties configured(String baseUrl) {
        LlmProperties properties = new LlmProperties();
        properties.setEnabled(true);
        properties.setApiKey("test-only-key");
        properties.setBaseUrl(baseUrl);
        return properties;
    }
}
