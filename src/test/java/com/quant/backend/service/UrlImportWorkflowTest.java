package com.quant.backend.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.quant.backend.ai.ClaudeClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:url-tests;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop", "spring.flyway.enabled=false",
        "quant.jwt.secret=${random.uuid}${random.uuid}"
})
@AutoConfigureMockMvc
@Transactional
class UrlImportWorkflowTest {
    @Autowired MockMvc api;
    @Autowired ObjectMapper json;
    @MockBean RecipePageFetcher fetcher;
    @MockBean ClaudeClient provider;

    @Test void authenticatedReviewAndExplicitConfirmPreserveSourceAndAccountIsolation() throws Exception {
        String path = "/api/recipes/import-url";
        String url = "https://recipe.example/suppe";
        String request = json.writeValueAsString(Map.of("url", url));
        api.perform(post(path).contentType("application/json").content(request))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(fetcher, provider);

        String owner = register("owner");
        api.perform(post(path).header("Authorization", owner).contentType("application/json")
                    .content(json.writeValueAsString(Map.of("url", "http://recipe.example"))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("recipe_url_invalid"));
        verifyNoInteractions(fetcher, provider);

        String html = "<article><h2>Ingredients</h2><p>2 carrots</p><h2>Directions</h2><p>Chop and boil.</p></article>";
        when(fetcher.fetch(URI.create(url))).thenReturn(new RecipePageFetcher.Page(
                URI.create(url), html.getBytes(StandardCharsets.UTF_8), "UTF-8"));
        when(provider.complete(anyString())).thenReturn("""
                {"title":"Soup","servings":4,"ingredients":[{"amount":2,"item":"carrots"}],
                "steps":[{"step":1,"instruction":"Chop and boil."}]}
                """);
        var preview = api.perform(post(path).header("Authorization", owner)
                    .contentType("application/json").content(request))
                .andExpect(status().isOk()).andExpect(jsonPath("$.metadata.source_url").value(url))
                .andExpect(jsonPath("$.metadata.import_method").value("url"))
                .andExpect(jsonPath("$.servings").value(4))
                .andExpect(jsonPath("$.ingredients[0].amount").value(2))
                .andReturn().getResponse().getContentAsString();
        api.perform(get("/api/recipes").header("Authorization", owner))
                .andExpect(status().isOk()).andExpect(content().json("[]"));

        var draft = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(preview);
        draft.put("title", "Edited soup");
        var saved = api.perform(post(path + "/confirm").header("Authorization", owner)
                    .contentType("application/json").content(json.writeValueAsBytes(draft)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.title").value("Edited soup"))
                .andReturn().getResponse().getContentAsString();
        assertNotEquals(draft.path("id").asText(), json.readTree(saved).path("id").asText());
        api.perform(post(path + "/confirm").header("Authorization", owner)
                    .contentType("application/json").content(json.writeValueAsBytes(draft)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("recipe_url_duplicate"));
        api.perform(post(path).header("Authorization", owner).contentType("application/json").content(request))
                .andExpect(status().isConflict());
        verify(fetcher, times(1)).fetch(URI.create(url));

        String other = register("other");
        api.perform(get("/api/recipes").header("Authorization", other))
                .andExpect(status().isOk()).andExpect(content().json("[]"));
        api.perform(post(path).header("Authorization", other).contentType("application/json").content(request))
                .andExpect(status().isOk());
    }

    private String register(String name) throws Exception {
        var response = api.perform(post("/api/auth/register").contentType("application/json")
                .content(json.writeValueAsBytes(Map.of("username", name, "email", name+"@example.test",
                        "password", java.util.UUID.randomUUID().toString()))))
                .andExpect(status().isOk()).andReturn().getResponse();
        return "Bearer " + json.readTree(response.getContentAsByteArray()).path("token").asText();
    }
}
