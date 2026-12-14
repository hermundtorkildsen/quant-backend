package com.quant.backend.service;

import org.junit.jupiter.api.Test;
import java.net.URI;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class RecipePageContentTest {
    private final RecipePageContent extractor = new RecipePageContent();

    @Test void readsStructuredRecipeAndOrderedSectionsWithoutExecutingScripts() {
        String result = extract("""
                <script>fetch('/should-not-execute')</script>
                <script type="application/ld+json">{
                  "@graph":[{"@type":"WebPage"},{"@type":["Thing","Recipe"],
                    "name":"Løksuppe","recipeYield":["4 porsjoner","1 gryte"],
                    "recipeIngredient":["2 løk",{"@type":"PropertyValue","value":"1/2","unitText":"ts","name":"salt"}],
                    "recipeInstructions":[{"@type":"HowToSection","name":"Valgfritt tilbehør","itemListElement":[
                      {"@type":"HowToStep","text":"Kutt løk."},{"@type":"HowToStep","text":"Kok."}]}]
                  }]
                }</script><p>Do not use this paragraph.</p>
                """);
        assertTrue(result.contains("4 porsjoner"));
        assertTrue(result.contains("2 løk"));
        assertTrue(result.contains("1/2 ts salt"));
        assertTrue(result.indexOf("Valgfritt tilbehør") < result.indexOf("Kutt løk."));
        assertTrue(result.indexOf("Kutt løk.") < result.indexOf("Kok."));
        assertFalse(result.contains("should-not-execute"));
        assertFalse(result.contains("Do not use"));
    }

    @Test void ordinaryHtmlUsesVisibleRecipeAndRejectsUnrelatedPages() {
        var text = extract("""
                <html><head><title>Suppe</title></head><body><nav>Menu</nav><main>
                <h2>Ingredienser</h2><ul><li>2 løk</li><li>0,5 ts salt</li></ul>
                <h2>Fremgangsmåte</h2><ol><li>Kutt løken.</li><li>Kok.</li></ol>
                </main></body></html>
                """);
        assertTrue(text.contains("0,5 ts salt"));
        assertTrue(text.startsWith("Oppskrift: Suppe\n"));
        assertTrue(text.contains("Kutt løken."));
        assertFalse(text.contains("Menu"));
        assertEquals("recipe_not_found_on_page", assertThrows(UrlImportException.class,
                () -> extract("<main><h1>En side</h1><p>Kontakt oss</p></main>")).code());
    }

    @Test void keepsTableQuantitiesTogetherAndAcceptsProcedureHeadings() {
        String result = extract("""
                <html><title>Waffles | Example</title><body><h2>Overview</h2><main>
                <header><h1>Waffles</h1></header>
                <span class="servings-value">4</span>
                <h2>Ingredients</h2><table><tr><td>2 dl</td><td>flour</td></tr>
                <tr><td>1/2 tsp</td><td>salt</td></tr></table>
                <h2>Procedure</h2><ol><li>Mix the ingredients.</li><li>Bake.</li></ol>
                <div id="comments">Unrelated reader recipe</div></main></body></html>
                """);
        assertTrue(result.startsWith("Oppskrift: Waffles\nPorsjoner / recipe yield: 4"));
        assertTrue(result.contains("2 dl flour"));
        assertTrue(result.contains("1/2 tsp salt"));
        assertFalse(result.contains("Unrelated reader recipe"));
    }

    @Test void rejectsTwoCompleteHtmlRecipesInsteadOfCombiningThem() {
        var failure = assertThrows(UrlImportException.class, () -> extract("""
                <main><h2>Standard pancakes</h2><h3>Ingredients</h3><ul><li>2 eggs</li></ul>
                <h3>Procedure</h3><ol><li>Whisk and fry.</li></ol>
                <h2>Vegan pancakes</h2><h3>Materials</h3><ul><li>1 banana</li></ul>
                <h3>Steps</h3><ol><li>Mash and cook.</li></ol></main>
                """));
        assertEquals("recipe_not_found_on_page", failure.code());
    }

    @Test void acceptsMultipleIngredientGroupsInOneHtmlRecipe() {
        String result = extract("""
                <main><h1>Pancakes</h1><h2>Ingredients</h2>
                <h3>Batter</h3><ul><li>2 eggs</li></ul>
                <h3>Topping</h3><ul><li>1 banana</li></ul>
                <h2>Procedure</h2><ol><li>Whisk and fry.</li><li>Add topping.</li></ol></main>
                """);
        assertTrue(result.contains("2 eggs"));
        assertTrue(result.contains("1 banana"));
        assertTrue(result.contains("Add topping."));
    }

    private String extract(String html) {
        return extractor.extract(new RecipePageFetcher.Page(URI.create("https://recipe.example/suppe"),
                html.getBytes(StandardCharsets.UTF_8), "UTF-8"));
    }
}
