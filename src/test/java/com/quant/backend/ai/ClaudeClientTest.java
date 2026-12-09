package com.quant.backend.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;

class ClaudeClientTest {
    private final ClaudeClient client = new ClaudeClient();
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void textAndImageRequestsUseLowCostModelAndPreserveContent() throws Exception {
        String prompt = "Recipe: \"bread\"\nMix flour";
        String textBody = ReflectionTestUtils.invokeMethod(client, "buildTextRequestBody", prompt);
        String imageBody = ReflectionTestUtils.invokeMethod(client, "buildImageRequestBody",
                prompt, new byte[]{1, 2, 3}, "image/png");
        for (String body : new String[]{textBody, imageBody}) {
            JsonNode request = mapper.readTree(body);
            assertEquals("claude-haiku-5-5", request.path("model").asText());
            assertEquals("low", request.path("output_config").path("effort").asText());
            assertEquals(4096, request.path("max_tokens").asInt());
        }
        assertEquals(prompt, mapper.readTree(textBody).at("/messages/0/content").asText());
        assertEquals(prompt, mapper.readTree(imageBody).at("/messages/0/content/1/text").asText());
        assertEquals("AQID", mapper.readTree(imageBody).at("/messages/0/content/0/source/data").asText());
    }

    @Test
    void readsTextAfterThinkingAndCombinesTextBlocks() {
        assertEquals("Bread recipe", parse("""
                {"stop_reason":"end_turn","content":[
                  {"type":"thinking","thinking":"","signature":"test"},
                  {"type":"text","text":"Bread "},
                  {"type":"text","text":"recipe"}]}
                """));
    }

    @Test
    void rejectsIncompleteOrRefusedResponses() {
        for (String reason : new String[]{"max_tokens", "refusal", "model_context_window_exceeded"}) {
            assertNull(parse("{\"stop_reason\":\"" + reason
                    + "\",\"content\":[{\"type\":\"text\",\"text\":\"partial\"}]}"));
        }
    }

    @Test
    void handlesTextOnlyMissingTextAndMalformedResponses() {
        assertEquals("recipe", parse("{\"content\":[{\"type\":\"text\",\"text\":\"recipe\"}]}"));
        assertNull(parse("{\"content\":[{\"type\":\"thinking\",\"thinking\":\"hidden\"}]}"));
        assertNull(parse("{\"content\":[]}"));
        assertNull(parse("not json"));
    }

    private String parse(String response) {
        return ReflectionTestUtils.invokeMethod(client, "parseResponse", response);
    }
}
