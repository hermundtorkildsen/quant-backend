package com.quant.backend.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.quant.backend.ai.ClaudeClient;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class HybridUrlRecipeImporterTest {
    private final ClaudeClient model = mock(ClaudeClient.class);
    private final HybridUrlRecipeImporter importer = new HybridUrlRecipeImporter(new ObjectMapper(), model);

    @Test void visibleOrderingAndGuidanceArePreservedAlongsideMetadata() {
        var recipe = previews("""
                <h1>Pan pizza</h1>
                <script type="application/ld+json">
                {"@type":"Recipe","name":"Pan pizza","recipeYield":"Makes 12 pieces",
                "recipeIngredient":["300 g flour","200 g tomatoes"],
                "recipeInstructions":[{"@type":"HowToStep","text":"Simmer the tomatoes for 20 minutes."},
                {"@type":"HowToSection","name":"Slow simmer (optional)","itemListElement":[
                {"@type":"HowToStep","text":"Simmer over low heat instead."}]}]}
                </script>
                <article><h2>Ingredients</h2><div>
                <h3>Sauce</h3><ul><li>200 g tomatoes</li></ul>
                <h3>Dough</h3><ul><li>300 g flour</li></ul></div>
                <h2>Directions</h2><ol><li>Simmer the tomatoes for 20 minutes. Stir halfway through cooking.</li></ol>
                <p>*For a thicker sauce, start with 150 g tomatoes.</p></article>
                """).get(0);
        assertEquals("Pan pizza", recipe.getTitle());
        assertEquals(List.of("Sauce", "Dough"), recipe.getIngredients().stream().map(i -> i.getSection()).toList());
        assertEquals(200.0, recipe.getIngredients().get(0).getAmount());
        assertNull(recipe.getServings());
        assertEquals(List.of("Makes 12 pieces"), recipe.getMetadata().getUrlDetails().yields());
        assertTrue(recipe.getMetadata().getUrlDetails().notes().stream().anyMatch(n -> n.contains("150 g")));
        assertEquals(1, recipe.getSteps().size());
        assertTrue(recipe.getSteps().get(0).getInstruction().contains("Stir halfway"));
        assertEquals("Simmer over low heat instead.", recipe.getMetadata().getUrlDetails().alternatives().get(0).steps().get(0));
        verify(model, never()).complete(anyString());
    }

    @Test void keepsNorwegianRangesOutOfNumericScalingAndFlagsConflicts() {
        var recipe = previews("""
                <h1>Gulrotsuppe</h1>
                <script type="application/ld+json">
                {"@type":"Recipe","name":"Gulrotsuppe","recipeYield":"4 porsjoner",
                "recipeIngredient":["2-3 gulrøtter","1 ts karri","1 liten klype salt"],
                "recipeInstructions":["Kok til gulrøttene er møre."]}
                </script>
                <article><h2>Ingredienser</h2><table>
                <tr><td>2-3</td><td>gulrøtter</td></tr><tr><td>2 ts</td><td>karri</td></tr>
                <tr><td>1 liten klype</td><td>salt</td></tr></table>
                <h2>SLIK GJØR DU</h2><p>Kok til gulrøttene er møre.</p></article>
                """).get(0);
        assertEquals(4, recipe.getServings());
        assertNull(recipe.getIngredients().get(0).getAmount());
        assertNull(recipe.getIngredients().get(1).getAmount());
        assertTrue(recipe.getIngredients().get(1).getItem().contains("2 ts karri"));
        assertTrue(recipe.getIngredients().get(1).getItem().contains("1 ts karri"));
        assertTrue(recipe.getMetadata().getUrlDetails().warnings().stream().anyMatch(s -> s.contains("Ulike mengder")));
    }

    @Test void modelOnlyLabelsExactSourceSuffixAndCannotAddQuantitiesOrIngredients() {
        when(model.isConfigured()).thenReturn(true);
        when(model.complete(anyString())).thenReturn("""
                {"i0":"poteter","i1":{"amount":10,"item":"garlic"},"i99":"butter"}
                """);
        var recipe = previews("""
                <h1>Suppe</h1><article><h2>Ingredienser</h2>
                <ul><li>2-4 poteter</li><li>1/0 ts salt</li><li>500 ml kraft</li></ul>
                <h2>Fremgangsmåte</h2><p>Kok til potetene er møre.</p></article>
                """).get(0);
        assertEquals(3, recipe.getIngredients().size());
        assertNull(recipe.getIngredients().get(0).getAmount());
        assertEquals("poteter", recipe.getIngredients().get(0).getItem());
        assertEquals("2-4 poteter", recipe.getIngredients().get(0).getNotes());
        assertNull(recipe.getIngredients().get(1).getAmount());
        assertEquals(500.0, recipe.getIngredients().get(2).getAmount());
        verify(model).complete(argThat(prompt -> prompt.contains("\"i0\"")
                && !prompt.contains("500 ml kraft") && !prompt.contains("Kok til potetene")));
    }

    @Test void splitsParallelNumberedDishesAndRetainsTheirSubgroups() {
        var recipes = previews("""
                <h1>To småretter</h1><article><h3>Ingredienser</h3><div>
                <h4>1. Suppe</h4><ul><li>2 gulrøtter</li></ul>
                <h4>Topping</h4><ul><li>1 ss olje</li></ul>
                <h4>2. Salat</h4><ul><li>1 agurk</li></ul></div>
                <h3>Slik gjør du</h3><div><p>1. SUPPE</p><p>Kok gulrøttene.</p>
                <p>2. SALAT</p><p>Skjær opp agurken.</p></div></article>
                """);
        assertEquals(List.of("Suppe", "Salat"), recipes.stream().map(r -> r.getTitle()).toList());
        assertEquals("Topping", recipes.get(0).getIngredients().get(1).getSection());
        assertEquals("Skjær opp agurken.", recipes.get(1).getSteps().get(0).getInstruction());
    }

    @Test void handlesProcedureAndStructuredUnitsWithoutExecutingPageScripts() {
        var html = previews("""
                <header><h1>Waffles</h1></header><article><h2>Ingredients</h2>
                <table><tr><td>1/2</td><td>tsp</td><td>salt</td></tr></table>
                <h2>Procedure</h2><ol><li>Mix and cook.</li></ol>
                <div id="comments"><p>Reader commentary.</p></div></article>
                """).get(0);
        assertEquals("Waffles", html.getTitle());
        assertEquals(0.5, html.getIngredients().get(0).getAmount());
        assertEquals("tsp", html.getIngredients().get(0).getUnit());
        assertEquals(1, html.getSteps().size());
        var structured = previews("""
                <script>fetch('/must-not-execute')</script>
                <script type="application/ld+json">{"@graph":[{"@type":["Thing","Recipe"],"name":"Soup",
                "recipeIngredient":[{"value":"1/2","unitCode":"LTR","name":"stock"}],
                "recipeInstructions":[{"@type":"HowToStep","text":"Heat the stock."}]}]}</script>
                """).get(0);
        assertEquals("l", structured.getIngredients().get(0).getUnit());
        assertEquals(0.5, structured.getIngredients().get(0).getAmount());
        assertThrows(UrlImportException.class, () -> previews("<article><h1>Contact</h1></article>"));
    }

    @Test void keepsFootnotesInInlineContainersAndRecognizesSpelledOutServings() {
        var recipes = previews("""
                <main><h1>Pancake recipes</h1>
                <h2>Standard</h2><h3>Ingredients</h3><ul><li>1 cup flour (Note 1)</li></ul>
                <h3>Directions</h3><ol><li>Mix and cook.</li></ol>
                <h3>Recipe Notes:</h3><div><span><b>1. Flour</b> Keep the full measurement when using whole wheat.</span></div>
                <h2>Vegan</h2><p>Makes about 5-6 pancakes (serves two people well).</p>
                <h3>Ingredients</h3><ul><li>1 banana</li></ul>
                <h3>Directions</h3><ol><li>Mash and cook.</li></ol>
                </main>
                """);
        assertEquals(2, recipes.size());
        assertTrue(recipes.get(0).getMetadata().getUrlDetails().notes().stream()
                .anyMatch(note -> note.contains("full measurement")));
        assertNull(recipes.get(0).getServings());
        assertEquals(2, recipes.get(1).getServings());
        assertTrue(recipes.get(1).getMetadata().getUrlDetails().yields().contains("serves two people"));
    }

    private List<com.quant.backend.dto.RecipeDto> previews(String html) {
        return importer.previews(new RecipePageFetcher.Page(URI.create("https://example.test/recipe"),
                html.getBytes(StandardCharsets.UTF_8), "UTF-8"));
    }
}
