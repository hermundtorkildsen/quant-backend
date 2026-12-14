package com.quant.backend.service;

import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.NodeVisitor;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

@Component
class RecipePageContent {
    private static final int MAX_TEXT = 24_000;
    private static final Pattern INGREDIENT_MARKER =
            Pattern.compile("(?im)^\\s*(ingredients?|ingredienser|ingredienser til|du trenger)\\b");
    private static final Pattern METHOD_MARKER =
            Pattern.compile("(?im)^\\s*(instructions?|directions?|method|preparation|fremgangsmåte|slik gjør du|tilberedning|framgangsmåte)\\b");
    private final ObjectMapper json = new ObjectMapper();

    RecipePageContent() {
        json.getFactory().setStreamReadConstraints(StreamReadConstraints.builder()
                .maxNestingDepth(48).maxStringLength(80_000).build());
    }

    String extract(RecipePageFetcher.Page page) {
        Document document;
        try {
            document = Jsoup.parse(new ByteArrayInputStream(page.body()), page.charset(), page.url().toString());
        } catch (IOException | IllegalArgumentException e) {
            throw UrlImportException.notRecipe();
        }

        for (var block : document.select("script[type=application/ld+json]").stream().limit(24).toList()) {
            String data = block.data();
            if (data.isBlank() || data.length() > 220_000) continue;
            JsonNode node;
            try {
                node = json.readTree(data);
            } catch (IOException e) {
                continue;
            }
            var recipe = recipeNode(node, 0);
            if (recipe != null) {
                var ingredients = values(recipe.path("recipeIngredient"));
                var steps = values(recipe.path("recipeInstructions"));
                if (!ingredients.isEmpty() && !steps.isEmpty()) {
                    return recipeText(scalar(recipe.path("name")), values(recipe.path("recipeYield")),
                            ingredients, steps);
                }
            }
        }
        var microdata = document.selectFirst("[itemscope][itemtype$=/Recipe]");
        if (microdata != null) {
            var ingredients = fields(microdata, "recipeIngredient");
            var steps = fields(microdata, "recipeInstructions");
            if (!ingredients.isEmpty() && !steps.isEmpty()) {
                return recipeText(String.join(" ", fields(microdata, "name")),
                        fields(microdata, "recipeYield"), ingredients, steps);
            }
        }

        document.select("script,style,noscript,template,iframe,svg,nav,header,footer,aside,form").remove();
        var main = document.selectFirst("article, main, [role=main]");
        String visible = visibleText(main == null ? document.body() : main);
        if (!INGREDIENT_MARKER.matcher(visible).find() || !METHOD_MARKER.matcher(visible).find()) {
            throw UrlImportException.notRecipe();
        }
        return bounded("Oppskrift: " + clean(document.title()) + "\n" + visible);
    }

    private static JsonNode recipeNode(JsonNode node, int depth) {
        if (node == null || depth > 20) return null;
        if (node.isObject() && recipeType(node.path("@type"))) return node;
        if (node.isArray() || node.isObject()) {
            for (var child : node) {
                var found = recipeNode(child, depth + 1);
                if (found != null && found.hasNonNull("recipeIngredient") && found.hasNonNull("recipeInstructions")) return found;
            }
        }
        return null;
    }

    private static boolean recipeType(JsonNode node) {
        if (node.isArray()) {
            for (var type : node) if (recipeType(type)) return true;
            return false;
        }
        String type = node.asText("").toLowerCase(Locale.ROOT);
        return type.equals("recipe") || type.equals("https://schema.org/recipe")
                || type.equals("http://schema.org/recipe") || type.equals("schema:recipe");
    }

    private static List<String> values(JsonNode node) {
        var result = new ArrayList<String>();
        flatten(node, result, 0);
        return result;
    }

    private static void flatten(JsonNode node, List<String> result, int depth) {
        if (depth > 16 || result.size() >= 160) return;
        if (node.isArray()) {
            for (var child : node) flatten(child, result, depth + 1);
            return;
        }
        if (node.isObject()) {
            if (node.has("itemListElement")) {
                flatten(node.path("itemListElement"), result, depth + 1);
                return;
            }
            if (node.has("item")) {
                flatten(node.path("item"), result, depth + 1);
                return;
            }
            if (node.has("text")) {
                flatten(node.path("text"), result, depth + 1);
                return;
            }
            String quantity = String.join(" ", scalar(node.path("value")), scalar(node.path("unitText")),
                    scalar(node.path("name"))).strip();
            if (!quantity.isBlank()) result.add(quantity);
            return;
        }
        String value = scalar(node);
        if (!value.isBlank()) result.add(value);
    }

    private static String scalar(JsonNode node) {
        return node.isTextual() || node.isNumber() ? clean(node.asText()) : "";
    }

    private static List<String> fields(Element scope, String property) {
        return scope.select("[itemprop=" + property + "]").stream().limit(160)
                .map(el -> clean(el.hasAttr("content") ? el.attr("content") : el.text()))
                .filter(value -> !value.isBlank()).toList();
    }

    private static String clean(String value) {
        if (value.length() > 4000) value = value.substring(0, 4000);
        return Jsoup.parseBodyFragment(value).text().strip();
    }

    private static String visibleText(Element root) {
        if (root == null) return "";
        var text = new StringBuilder();
        root.traverse(new NodeVisitor() {
            @Override public void head(Node node, int depth) {
                if (text.length() >= MAX_TEXT) return;
                if (node instanceof TextNode entry) {
                    String value = entry.text();
                    text.append(value, 0, Math.min(value.length(), MAX_TEXT - text.length()));
                }
            }

            @Override public void tail(Node node, int depth) {
                if (text.length() < MAX_TEXT && node instanceof Element el
                        && (el.isBlock() || el.normalName().equals("br"))) text.append('\n');
            }
        });
        return text.toString();
    }

    private static String recipeText(String name, List<String> yield, List<String> ingredients, List<String> steps) {
        return bounded("Oppskrift: " + name + "\nPorsjoner / recipe yield: " + String.join(", ", yield)
                + "\nIngredienser:\n" + String.join("\n", ingredients)
                + "\nFremgangsmåte:\n" + String.join("\n", steps));
    }

    private static String bounded(String text) {
        if (text.length() > MAX_TEXT) throw UrlImportException.tooLarge();
        return text;
    }
}
