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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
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

        String html = "<h1>Soup</h1><article><span class='servings-value'>4</span>"
                + "<h2>Ingredients</h2><p>2 carrots</p><h2>Directions</h2><p>Chop and boil.</p></article>";
        when(fetcher.fetch(URI.create(url))).thenReturn(new RecipePageFetcher.Page(
                URI.create(url), html.getBytes(StandardCharsets.UTF_8), "UTF-8"));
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
        String savedId = json.readTree(saved).path("id").asText();
        draft.put("id", savedId);
        ((com.fasterxml.jackson.databind.node.ObjectNode) draft.path("metadata")).remove("urlDetails");
        api.perform(post("/api/recipes").header("Authorization", owner)
                    .contentType("application/json").content(json.writeValueAsBytes(draft)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.metadata.urlDetails.yields[0]").value("Porsjoner: 4"));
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
        verify(provider, never()).complete(anyString());
    }

    @Test void candidateModeDoesNotMergeCardsOrBypassAuthorization() throws Exception {
        String url = "https://recipe.example/pancakes";
        String request = json.writeValueAsString(Map.of("url", url));
        String path = "/api/recipes/import-url?candidates=true";
        api.perform(post(path).contentType("application/json").content(request))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(fetcher, provider);
        String html = """
                <main><h1>Pancakes</h1>
                <h2>Original</h2><h3>Ingredients</h3><ul><li>2 eggs</li></ul>
                <h3>Directions</h3><ol><li>Whisk eggs and fry.</li></ol>
                <h2>Vegan</h2><h3>Ingredients</h3><ul><li>1 banana</li></ul>
                <h3>Directions</h3><ol><li>Mash banana and fry.</li></ol></main>
                """;
        when(fetcher.fetch(URI.create(url))).thenReturn(new RecipePageFetcher.Page(
                URI.create(url), html.getBytes(StandardCharsets.UTF_8), "UTF-8"));
        String owner = register("candidateowner");
        api.perform(post(path).header("Authorization", owner).contentType("application/json").content(request))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].title").value("Original"))
                .andExpect(jsonPath("$[0].ingredients[0].item").value("eggs"))
                .andExpect(jsonPath("$[1].title").value("Vegan"))
                .andExpect(jsonPath("$[1].ingredients[0].item").value("banana"));
        api.perform(post("/api/recipes/import-url").header("Authorization", owner)
                    .contentType("application/json").content(request))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.error").value("recipe_url_multiple"));
        api.perform(get("/api/recipes").header("Authorization", owner))
                .andExpect(status().isOk()).andExpect(content().json("[]"));
        verify(provider, never()).complete(anyString());
    }

    private String register(String name) throws Exception {
        var response = api.perform(post("/api/auth/register").contentType("application/json")
                .content(json.writeValueAsBytes(Map.of("username", name, "email", name+"@example.test",
                        "password", java.util.UUID.randomUUID().toString()))))
                .andExpect(status().isOk()).andReturn().getResponse();
        return "Bearer " + json.readTree(response.getContentAsByteArray()).path("token").asText();
    }

    @Test void importedSourceDetailsSurviveReopeningAndAccountSharing() throws Exception {
        String owner = register("detailowner");
        String recipient = register("detailrecipient");
        String url = "https://recipe.example/sourced-details";
        String html = """
                <script type="application/ld+json">
                {"@type":"Recipe","name":"Recipe fixture","recipeYield":["4 servings","12 pieces"],
                "recipeIngredient":[{"name":"Sauce","itemListElement":["2-3 tbsp water"]},
                {"name":"Base","itemListElement":["200 g flour"]}],
                "recipeInstructions":[{"text":"Mix and bake."},{"name":"Slow method (optional)",
                "itemListElement":[{"text":"Rest before baking."}]}]}
                </script>
                """;
        when(fetcher.fetch(URI.create(url))).thenReturn(new RecipePageFetcher.Page(
                URI.create(url), html.getBytes(StandardCharsets.UTF_8), "UTF-8"));
        byte[] preview = api.perform(post("/api/recipes/import-url").header("Authorization", owner)
                        .contentType("application/json").content(json.writeValueAsBytes(Map.of("url", url))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        api.perform(get("/api/recipes").header("Authorization", owner)).andExpect(content().json("[]"));
        var saved = json.readTree(api.perform(post("/api/recipes/import-url/confirm")
                        .header("Authorization", owner).contentType("application/json").content(preview))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        String id = saved.path("id").asText();
        var original = json.readTree(api.perform(get("/api/recipes/" + id).header("Authorization", owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metadata.urlDetails.yields[1]").value("12 pieces"))
                .andExpect(jsonPath("$.metadata.urlDetails.alternatives[0].steps[0]").value("Rest before baking."))
                .andExpect(jsonPath("$.ingredients[0].section").value("Sauce"))
                .andExpect(jsonPath("$.ingredients[0].item").value("2-3 tbsp water"))
                .andExpect(jsonPath("$.ingredients[1].section").value("Base"))
                .andExpect(jsonPath("$.steps.length()").value(1))
                .andReturn().getResponse().getContentAsByteArray());
        assertTrue(original.path("ingredients").get(0).path("amount").isNull());
        api.perform(post("/api/recipes/" + id + "/share").header("Authorization", owner)
                        .contentType("application/json").content("{\"toUsername\":\"detailrecipient\"}"))
                .andExpect(status().isOk());
        var inbox = json.readTree(api.perform(get("/api/shares/inbox").header("Authorization", recipient))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        var accepted = json.readTree(api.perform(post("/api/shares/" + inbox.get(0).path("id").asText() + "/accept")
                        .header("Authorization", recipient))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        assertNotEquals(id, accepted.path("id").asText());
        assertEquals(original.path("metadata").path("urlDetails"), accepted.path("metadata").path("urlDetails"));
        assertEquals(original.path("ingredients"), accepted.path("ingredients"));
    }

    @Test void replayCapturedPagesThroughAuthenticatedPreview() throws Exception {
        String directory = System.getProperty("quant.urlAuditDirectory");
        assumeTrue(directory != null, "Set quant.urlAuditDirectory to replay the local source archive");
        Path root = Path.of(directory);
        Path output = Files.createDirectories(root.resolve("hybrid-api"));
        Map<Integer, Integer> expectedCandidates = Map.of(6, 4, 37, 2);
        for (int caseId : new int[]{1, 3, 4, 6, 7, 10, 13, 15, 16, 34, 36, 37}) {
            String code = "%02d".formatted(caseId);
            byte[] html = Files.readAllBytes(root.resolve("source").resolve(code + ".html"));
            URI url = URI.create(Files.readString(root.resolve("source").resolve(code + ".url")).strip());
            when(fetcher.fetch(url)).thenReturn(new RecipePageFetcher.Page(url, html, "UTF-8"));
            String user = register("case" + code);
            byte[] preview = api.perform(post("/api/recipes/import-url?candidates=true")
                            .header("Authorization", user).contentType("application/json")
                            .content(json.writeValueAsBytes(Map.of("url", url.toString()))))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
            var drafts = json.readTree(preview);
            assertEquals(expectedCandidates.getOrDefault(caseId, 1), drafts.size(), "case " + code);
            for (var draft : drafts) {
                assertTrue(draft.path("ingredients").size() > 0, "case " + code);
                assertTrue(draft.path("steps").size() > 0, "case " + code);
                assertEquals(url.toString(), draft.path("metadata").path("source_url").asText(), "case " + code);
            }
            api.perform(get("/api/recipes").header("Authorization", user)).andExpect(content().json("[]"));
            Files.write(output.resolve(code + ".json"), preview);
        }
        verify(provider, never()).complete(anyString());
    }
}
