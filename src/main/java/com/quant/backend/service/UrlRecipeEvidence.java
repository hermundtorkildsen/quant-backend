package com.quant.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/** Bounded, request-local evidence. No page content is persisted by this class. */
final class UrlRecipeEvidence {
    private static final int MAX_CANDIDATES = 8;
    private static final int MAX_ROWS = 120;
    private static final Pattern INGREDIENTS = Pattern.compile("(?iu)ingredients?( list)?|ingredienser|du trenger|materials");
    private static final Pattern METHOD = Pattern.compile("(?iu)instructions?|directions?|method|preparation|procedure|steps|fremgangsmåte|framgangsmåte|slik gjør du|tilberedning");
    private static final Pattern NOTES = Pattern.compile("(?iu)(recipe )?notes.*|tips.*|serving tips|oppbevaring|storage|merknader");
    private static final Pattern OPTIONAL = Pattern.compile("(?i)^(?:optional\\b|alternativ\\b|valgfri\\w*\\b|slow simmer\\b|to make waffles\\b)|\\(optional[,)]");
    private static final Pattern HEADING = Pattern.compile("h[1-6]");
    private static final Pattern NUMBERED = Pattern.compile("^\\s*(\\d{1,2})[.)]\\s+(.+)");
    private static final Pattern SERVINGS = Pattern.compile("(?iu)(?:servings?|serves|porsjoner?|antall personer)\\s*[: ]\\s*(\\d{1,3})|\\b(\\d{1,3})\\s*(?:(?:små|store|small|large)\\s+)?(?:servings?|porsjoner?|personer)\\b");
    private static final Pattern EQUIPMENT = Pattern.compile("(?iu)^(?:non[ -]stick (?:skillet|pan).*|spatula|whisk|mixing bowl|stekespade|stekepanne|bakebolle)$");
    private static final Pattern INLINE_YIELD = Pattern.compile("(?iu)\\b(?:makes|yields|gir)\\s+(?:(?:about|ca\\.?)\\s+)?"
            + "\\d{1,3}(?:\\s*(?:[-–]|to|til)\\s*\\d{1,3})?\\s+[\\p{L}][\\p{L} -]{1,45}");
    private static final Map<String, Integer> SPOKEN_COUNTS = Map.ofEntries(
            Map.entry("one", 1), Map.entry("two", 2), Map.entry("three", 3), Map.entry("four", 4),
            Map.entry("five", 5), Map.entry("six", 6), Map.entry("seven", 7), Map.entry("eight", 8),
            Map.entry("en", 1), Map.entry("to", 2), Map.entry("tre", 3), Map.entry("fire", 4),
            Map.entry("fem", 5), Map.entry("seks", 6), Map.entry("sju", 7), Map.entry("åtte", 8));
    private static final Pattern SPOKEN_SERVINGS = Pattern.compile(
            "(?iu)\\b(?:serves|til)\\s+(" + String.join("|", SPOKEN_COUNTS.keySet())
                    + ")\\s+(?:people|persons?|personer|gjester)\\b");
    private final ObjectMapper json;

    UrlRecipeEvidence(ObjectMapper json) {
        this.json = json;
    }

    record Line(String text, String group, boolean conflict) {
        Line(String text, String group) { this(text, group, false); }
    }
    record Candidate(String title, List<String> yields, List<Line> ingredients, List<Line> method,
                     List<String> notes, List<String> warnings) {}

    List<Candidate> read(RecipePageFetcher.Page page) {
        Document doc;
        try {
            doc = Jsoup.parse(new ByteArrayInputStream(page.body()), page.charset(), page.url().toString());
        } catch (IOException | IllegalArgumentException e) {
            throw UrlImportException.notRecipe();
        }
        var structured = structured(doc);
        doc.select("script, style, noscript, template, iframe, svg, nav, footer, .mw-editsection, #comments, "
                + ".comments-area, [role=navigation]").remove();
        Element title = doc.selectFirst("h1");
        if (title == null) title = doc.selectFirst("h2");
        String name = title == null ? doc.title() : title.text();
        var visible = visible(doc, name);
        if (structured.isEmpty()) return visible.stream().filter(c -> !c.method().isEmpty()).toList();
        if (visible.isEmpty() && structured.size() == 1) {
            var item = structured.get(0);
            var notes = new LinkedHashSet<>(item.notes());
            notes.addAll(sourceNotes(doc));
            return List.of(new Candidate(item.title(), item.yields(), item.ingredients(),
                    item.method(), List.copyOf(notes), item.warnings()));
        }
        var result = new ArrayList<Candidate>();
        var remaining = new ArrayList<>(visible);
        for (var item : structured) {
            var exact = remaining.stream().filter(v -> key(item.title()).equals(key(v.title()))).toList();
            var matches = exact.isEmpty() ? remaining.stream().filter(v -> related(item, v)).toList() : exact;
            if (exact.isEmpty() && matches.stream().map(v -> key(v.title())).distinct().count() > 1) {
                matches = List.of();
            }
            if (!matches.isEmpty()) {
                var resolved = matches;
                result.add(merge(item, resolved.get(0)));
                // Responsive copies of the same card are common. Other titles stay selectable.
                remaining.removeIf(v -> resolved.contains(v) && key(v.title()).equals(key(resolved.get(0).title())));
            } else {
                result.add(item);
            }
        }
        remaining.stream().filter(c -> !c.method().isEmpty()).forEach(result::add);
        if (result.size() == 1) {
            var item = result.get(0);
            var yields = new LinkedHashSet<>(item.yields());
            for (Element label : doc.select("[class*=servings-label]")) {
                if (label.nextElementSibling() == null) continue;
                String value = text(label) + " " + text(label.nextElementSibling());
                var serving = SERVINGS.matcher(value);
                if (serving.find()) {
                    String count = serving.group(1) != null ? serving.group(1) : serving.group(2);
                    if (item.yields().contains(count)) yields.add(value);
                }
            }
            return List.of(new Candidate(item.title(), List.copyOf(yields), item.ingredients(), item.method(),
                    item.notes(), item.warnings()));
        }
        return result.stream().limit(MAX_CANDIDATES).toList();
    }

    private List<Candidate> structured(Document doc) {
        Map<String, Candidate> results = new LinkedHashMap<>();
        for (Element script : doc.select("script[type=application/ld+json]").stream().limit(24).toList()) {
            String body = script.data();
            if (body.length() > 220_000) continue;
            try {
                collect(json.readTree(body), results, 0);
            } catch (IOException ignored) {
                // A malformed block does not hide other cards or visible content.
            }
        }
        for (Element item : doc.select("[itemscope][itemtype$=/Recipe]").stream().limit(MAX_CANDIDATES).toList()) {
            if (results.size() >= MAX_CANDIDATES) break;
            String title = item.select("[itemprop=name]").stream().map(e -> e.hasAttr("content") ? e.attr("content") : e.text())
                    .findFirst().orElse("");
            var ingredients = item.select("[itemprop=recipeIngredient]").stream().limit(MAX_ROWS)
                    .map(e -> new Line(text(e), null)).filter(e -> !e.text().isBlank()).toList();
            var method = item.select("[itemprop=recipeInstructions]").stream().limit(MAX_ROWS)
                    .map(e -> new Line(text(e), null)).filter(e -> !e.text().isBlank()).toList();
            if (!title.isBlank() && !ingredients.isEmpty() && !method.isEmpty()) {
                var yields = item.select("[itemprop=recipeYield]").stream().limit(8)
                        .map(e -> e.hasAttr("content") ? e.attr("content") : text(e)).toList();
                results.putIfAbsent(key(title), new Candidate(title, yields, ingredients, method, List.of(), List.of()));
            }
        }
        return List.copyOf(results.values());
    }

    private void collect(JsonNode node, Map<String, Candidate> results, int depth) {
        if (node == null || depth > 20 || results.size() >= MAX_CANDIDATES) return;
        var type = node.path("@type");
        if (isRecipe(type)) {
            var ingredients = lines(node.path("recipeIngredient"));
            var method = lines(node.path("recipeInstructions"));
            String title = scalar(node.path("name"));
            String id = scalar(node.path("@id"));
            if (!title.isBlank() && !ingredients.isEmpty() && !method.isEmpty()) {
                var yields = lines(node.path("recipeYield")).stream().limit(8).map(Line::text).toList();
                String description = scalar(node.path("description"));
                var notes = description.isBlank() ? List.<String>of() : List.of(description);
                results.putIfAbsent(id.isBlank() ? key(title) : id,
                        new Candidate(title, yields, ingredients, method, notes, List.of()));
            }
            return;
        }
        if (node.isContainerNode()) for (var child : node) collect(child, results, depth + 1);
    }

    private static boolean isRecipe(JsonNode type) {
        if (type.isArray()) {
            for (var value : type) if (isRecipe(value)) return true;
            return false;
        }
        return type.asText("").matches("(?i)(?:https?://schema\\.org/|schema:)?Recipe");
    }

    private static List<Line> lines(JsonNode node) {
        List<Line> result = new ArrayList<>();
        readLines(node, null, result, 0);
        return result;
    }

    private static void readLines(JsonNode node, String group, List<Line> out, int depth) {
        if (depth > 16 || out.size() >= MAX_ROWS) return;
        if (node.isArray()) {
            for (var child : node) readLines(child, group, out, depth + 1);
            return;
        }
        if (node.has("itemListElement")) {
            String name = scalar(node.path("name"));
            readLines(node.path("itemListElement"), name.isBlank() ? group : name, out, depth + 1);
            return;
        }
        if (node.has("item")) {
            readLines(node.path("item"), group, out, depth + 1);
            return;
        }
        String value;
        if (node.has("text")) {
            value = scalar(node.path("text"));
        } else if (node.isObject()) {
            String unit = scalar(node.path("unitText"));
            if (unit.isBlank()) unit = switch (node.path("unitCode").asText("").toUpperCase(Locale.ROOT)) {
                case "GRM" -> "g"; case "KGM" -> "kg"; case "MLT" -> "ml"; case "CLT" -> "cl";
                case "DLT" -> "dl"; case "LTR" -> "l"; case "G21" -> "cup";
                default -> scalar(node.path("unitCode"));
            };
            value = (scalar(node.path("value")) + " " + unit + " " + scalar(node.path("name"))).strip().replaceAll(" +", " ");
        } else {
            value = scalar(node);
        }
        if (!value.isBlank()) out.add(new Line(value, group));
    }

    private static List<Candidate> visible(Document doc, String pageTitle) {
        var headings = doc.select("h1,h2,h3,h4,h5,h6,[role=heading]").stream().limit(350).toList();
        var result = new ArrayList<Candidate>();
        for (int i = 0; i < headings.size() && result.size() < MAX_CANDIDATES; i++) {
            Element start = headings.get(i);
            if (!INGREDIENTS.matcher(label(start)).matches()) continue;
            Element method = null;
            for (int j = i + 1; j < headings.size(); j++) {
                Element next = headings.get(j);
                if (INGREDIENTS.matcher(label(next)).matches()) break;
                if (METHOD.matcher(label(next)).matches()) {
                    method = next;
                    break;
                }
            }
            if (method == null) continue;
            List<Line> ingredients = section(start, true);
            List<Line> steps = section(method, false);
            if (ingredients.isEmpty()) continue;
            var independentGroups = splitNumbered(ingredients, steps);
            if (independentGroups.size() > 1) {
                result.addAll(independentGroups);
                continue;
            }
            if (numberedGroups(ingredients).size() > 1) {
                // The page has separate numbered dishes but the method cannot be aligned safely.
                continue;
            }
            String title = pageTitle;
            Element parentHeading = i > 0 ? headings.get(i - 1) : null;
            if (parentHeading != null && parentHeading.tagName().matches("h[1-5]")
                    && parentHeading.tagName().compareTo(start.tagName()) < 0
                    && !METHOD.matcher(label(parentHeading)).matches()) {
                title = text(parentHeading);
            }
            if (INGREDIENTS.matcher(title).matches() || METHOD.matcher(title).matches()) continue;
            var yields = new ArrayList<String>();
            Element container = common(start, method);
            for (Element value : container.select("[itemprop=recipeYield], .servings-value, [class*=servings-label], "
                    + "[class*=item--yield]").stream().limit(4).toList()) {
                String amount = value.hasAttr("content") ? value.attr("content") : text(value);
                if (amount.matches("(?i)servings?|porsjoner?") && value.nextElementSibling() != null) {
                    amount += " " + text(value.nextElementSibling());
                }
                if (!amount.isBlank() && !amount.matches("(?iu)serves|servings?|yield|porsjoner?")) {
                    yields.add(amount.matches("\\d{1,3}") ? "Porsjoner: " + amount : amount);
                }
            }
            if (yields.isEmpty() && result.isEmpty()) {
                var row = container.select("tr").stream().map(UrlRecipeEvidence::text)
                        .filter(s -> s.matches("(?iu)^(servings?|porsjoner)\\s*:\\s*\\d{1,3}$")).findFirst();
                row.ifPresent(yields::add);
            }
            var introduction = new ArrayList<String>();
            for (Element row = headingWrapper(start).previousElementSibling(); row != null && row.is("p");
                 row = row.previousElementSibling()) {
                if (introduction.size() >= 3) break;
                String text = text(row);
                if (text.matches("(?isu).*\\b(?:makes|serves|gir|porsjoner)\\b.*")) introduction.add(text);
            }
            var notes = new ArrayList<>(notes(doc, headings, method));
            notes.addAll(introduction);
            steps.stream().map(Line::text).filter(UrlRecipeEvidence::isNote).forEach(notes::add);
            var inline = new LinkedHashSet<String>();
            for (String paragraph : introduction) addInlineYield(paragraph, inline);
            for (Line step : steps) addInlineYield(step.text(), inline);
            if (inline.size() == 1) yields.add(inline.iterator().next());
            for (String paragraph : introduction) {
                var serving = SPOKEN_SERVINGS.matcher(paragraph);
                if (serving.find()) yields.add(serving.group());
            }
            if (label(start).equalsIgnoreCase("materials")) {
                ingredients.stream().map(Line::text).filter(s -> EQUIPMENT.matcher(s).matches())
                        .map(s -> "Utstyr: " + s).forEach(notes::add);
                ingredients = ingredients.stream().filter(l -> !EQUIPMENT.matcher(l.text()).matches()).toList();
            }
            result.add(new Candidate(title, yields, ingredients, steps.stream()
                    .filter(line -> !isNote(line.text())).toList(), notes, List.of()));
        }
        return result.stream().limit(MAX_CANDIDATES).toList();
    }

    private static List<Candidate> splitNumbered(List<Line> ingredients, List<Line> steps) {
        var ingredientGroups = numberedGroups(ingredients);
        var stepGroups = numberedGroups(steps);
        if (ingredientGroups.size() < 2 || !ingredientGroups.keySet().equals(stepGroups.keySet())) return List.of();
        var out = new ArrayList<Candidate>();
        for (var entry : ingredientGroups.entrySet()) {
            var group = entry.getValue();
            var instructions = stepGroups.get(entry.getKey());
            if (group.isEmpty() || instructions.isEmpty()) return List.of();
            String title = NUMBERED.matcher(group.get(0).group()).replaceFirst("$2");
            var yields = new ArrayList<String>();
            var serving = SERVINGS.matcher(instructions.get(0).group());
            if (serving.find()) yields.add(serving.group());
            out.add(new Candidate(title, yields,
                    group.stream().map(l -> new Line(l.text(), NUMBERED.matcher(l.group()).matches() ? null : l.group())).toList(),
                    instructions.stream().filter(l -> !isNote(l.text())).map(l -> new Line(l.text(), null)).toList(),
                    instructions.stream().map(Line::text).filter(UrlRecipeEvidence::isNote).toList(), List.of()));
        }
        return out;
    }

    private static Map<Integer, List<Line>> numberedGroups(List<Line> lines) {
        Map<Integer, List<Line>> result = new LinkedHashMap<>();
        List<Line> current = null;
        for (var line : lines) {
            var match = NUMBERED.matcher(Objects.toString(line.group(), ""));
            if (match.matches()) current = result.computeIfAbsent(Integer.parseInt(match.group(1)), k -> new ArrayList<>());
            if (current != null) current.add(line);
        }
        return result;
    }

    private static List<Line> section(Element heading, boolean ingredients) {
        var output = new ArrayList<Line>();
        String group = null;
        int level = level(heading);
        for (Element anchor = heading; anchor != null && output.isEmpty()
                && !Set.of("main", "body", "html").contains(anchor.tagName()); anchor = anchor.parent()) {
            for (Element sibling = anchor.nextElementSibling(); sibling != null && output.size() < MAX_ROWS;
                 sibling = sibling.nextElementSibling()) {
                var heads = sibling.select("h1,h2,h3,h4,h5,h6");
                if (heads.stream().anyMatch(h -> level(h) <= level
                        && !label(h).matches("(?i)nutrition|næringsinnhold"))) break;
                if (sibling.is("button, form, nav, section[id*=comment], [role=navigation]")) continue;
                // Ingredient controls and nutrition tables follow the actual ingredient list on many pages.
                if (ingredients && !output.isEmpty() && (sibling.is("button, form")
                        || text(sibling).matches("(?is)^(næringsinnhold|nutrition|featured products).*"))) break;
                var rows = sibling.select("h1,h2,h3,h4,h5,h6,tr,li,p,strong,b");
                if (rows.isEmpty() && sibling.children().isEmpty() && sibling.is("p,li")) rows.add(sibling);
                boolean list = sibling.is("ul,ol,table") || sibling.selectFirst("ul,ol,table") != null;
                for (Element row : rows) {
                    if (output.size() >= MAX_ROWS) break;
                    if (HEADING.matcher(row.tagName()).matches()) {
                        String label = label(row);
                        if (!label.matches("(?i)(?:step|trinn)\\s*\\d+|nutrition|næringsinnhold")) group = label;
                        continue;
                    }
                    if (row.is("strong,b")) {
                        if (!ingredients && row.parent() != null && row.parent().is("p")
                                && NUMBERED.matcher(text(row)).matches() && text(row).equals(text(row.parent()))) {
                            group = text(row);
                        }
                        continue;
                    }
                    if (row.is("li") && row.selectFirst("ul,ol") != null) continue;
                    if (row.is("p") && row.closest("li,td,th") != null) continue;
                    if (ingredients && list && row.is("p")) continue;
                    String raw = text(row);
                    if (!ingredients && raw.matches("(?iu)^vintips:?$|^wine (pairing|suggestions):?$")) return output;
                    if (!ingredients && row.is("p") && isNumberedTitle(row, raw)) {
                        group = raw;
                        continue;
                    }
                    raw = raw.replaceFirst("(?i)^(?:step|trinn)\\s*\\d+\\s*", "")
                            .replaceFirst("^\\d+\\.\\s*", "").replaceFirst("^[▢□☐]\\s*", "");
                    if (raw.isBlank() || raw.matches("(?i)^(velbekomme!?|har du laget oppskriften\\?.*|print|cook mode.*)$")) continue;
                    output.add(new Line(raw, group));
                }
                if (!ingredients && !output.isEmpty() && sibling.tagName().equals("div")
                        && !groupedSibling(sibling.nextElementSibling())) break;
                if (ingredients && !output.isEmpty() && sibling.tagName().equals("div")
                        && !groupedSibling(sibling.nextElementSibling())) break;
            }
        }
        return output;
    }

    private static boolean groupedSibling(Element sibling) {
        return sibling != null && sibling.is("div") && sibling.selectFirst("h3,h4,h5,h6") != null
                && sibling.selectFirst("ul li,table tr") != null;
    }

    private static boolean isNumberedTitle(Element row, String text) {
        var match = NUMBERED.matcher(text);
        if (!match.matches() || text.length() > 180) return false;
        var strong = row.selectFirst("strong,b");
        if (strong != null && text(strong).equals(text)) return true;
        String words = match.group(2).split("\\(", 2)[0];
        long letters = words.codePoints().filter(Character::isLetter).count();
        long upper = words.codePoints().filter(Character::isUpperCase).count();
        return letters >= 4 && upper * 5 >= letters * 4;
    }

    private static boolean isNote(String text) {
        return text.matches("(?iu)^(tips|merknad|note)\\s*:.*")
                || text.matches("(?iu)^(?:en topping|a topping)\\b.*(?:smaker også godt|also tastes good).*");
    }

    private static void addInlineYield(String text, Set<String> yields) {
        var match = INLINE_YIELD.matcher(text);
        if (match.find()) yields.add(match.group().trim());
    }

    private static List<String> notes(Document doc, List<Element> headings, Element method) {
        var result = new LinkedHashSet<String>(sourceNotes(doc));
        var methodContainer = method.parent();
        for (int i = headings.indexOf(method) + 1; i < headings.size() && result.size() < 20; i++) {
            var heading = headings.get(i);
            if (level(heading) <= level(method) && !NOTES.matcher(label(heading)).matches()) break;
            if (NOTES.matcher(label(heading)).matches()) {
                var direct = noteBlocks(heading);
                if (direct.isEmpty()) section(heading, false).stream().limit(8).map(Line::text).forEach(result::add);
                else result.addAll(direct);
            }
        }
        if (methodContainer != null) {
            methodContainer.select("p").stream().map(UrlRecipeEvidence::text)
                    .filter(s -> s.matches("(?is).*(oppbevar|airtight|freezer).*"))
                    .limit(3).forEach(result::add);
        }
        return result.stream().limit(20).toList();
    }

    private static List<String> noteBlocks(Element heading) {
        var body = heading.nextElementSibling();
        if (body == null) body = headingWrapper(heading).nextElementSibling();
        if (body == null || !body.is("div, section, ul, ol") || body.selectFirst("h1,h2,h3") != null) {
            return List.of();
        }
        return body.children().stream().filter(e -> e.is("div,p,li,span"))
                .map(UrlRecipeEvidence::text).filter(s -> s.length() > 20).limit(8).toList();
    }

    private static List<String> sourceNotes(Document doc) {
        var result = new LinkedHashSet<String>();
        for (Element p : doc.select("p,li").stream().limit(2200).toList()) {
            String text = text(p);
            if (text.length() < 15 || text.length() > 2000) continue;
            // Retain explicit ingredient footnotes and substitution paragraphs, including ones outside the card.
            if (text.matches("(?is)^[*†‡].*\\d.*")
                    || text.matches("(?is).*\\b(substitutt til|substitute for|substitut(?:e|ing) .* with|erstatte .* med)\\b.*")
                    && p.is("p")) result.add(text);
            if (result.size() >= 12) break;
        }
        return List.copyOf(result);
    }

    private static Element common(Element first, Element second) {
        for (Element ancestor = first.parent(); ancestor != null; ancestor = ancestor.parent()) {
            if (second.parents().contains(ancestor)) return ancestor;
        }
        return first;
    }

    private static Element headingWrapper(Element heading) {
        var wrapper = heading.parent();
        return wrapper != null && wrapper.is("div,header") && wrapper.select("h1,h2,h3,h4,h5,h6").size() == 1
                && text(wrapper).equals(text(heading)) ? wrapper : heading;
    }

    private static boolean related(Candidate first, Candidate second) {
        if (key(first.title()).equals(key(second.title()))) return true;
        long shared = first.ingredients().stream().filter(a -> second.ingredients().stream()
                .anyMatch(b -> equivalent(a.text(), b.text()))).count();
        return shared >= 2 && shared * 4 >= 3 * Math.max(first.ingredients().size(), second.ingredients().size());
    }

    private static Candidate merge(Candidate metadata, Candidate visible) {
        var warnings = new ArrayList<String>();
        var ingredients = align(metadata.ingredients(), visible.ingredients(), warnings, true);
        var method = align(metadata.method(), visible.method(), warnings, false);
        var yields = new LinkedHashSet<>(metadata.yields());
        yields.addAll(visible.yields());
        var notes = new LinkedHashSet<>(visible.notes());
        notes.addAll(metadata.notes());
        return new Candidate(metadata.title(), List.copyOf(yields), ingredients, method, List.copyOf(notes), warnings);
    }

    private static List<Line> align(List<Line> metadata, List<Line> visible, List<String> warnings, boolean ingredients) {
        var matched = new HashSet<Integer>();
        var matchedVisible = new HashSet<Line>();
        var ordered = new ArrayList<Line>();
        for (Line line : visible) {
            for (int i = 0; i < metadata.size(); i++) {
                var field = metadata.get(i);
                if (matched.contains(i) || !equivalent(field.text(), line.text())) continue;
                matched.add(i);
                matchedVisible.add(line);
                String group = line.group() != null ? line.group() : field.group();
                ordered.add(new Line(line.text(), group));
                break;
            }
        }
        if (ingredients && matched.size() < metadata.size()) {
            // Unmatched rows can be conflicting quantities or unrelated markup. Keep them as review evidence.
            for (int i = 0; i < metadata.size() && warnings.size() < 12; i++) {
                if (matched.contains(i)) continue;
                var field = metadata.get(i);
                var conflict = visible.stream().filter(line -> sameWords(field.text(), line.text())).findFirst();
                if (conflict.isPresent()) warnings.add("Ulike mengder i kilden: " + limit(field.text(), 360)
                        + " / " + limit(conflict.get().text(), 360));
            }
            // Do not fabricate an ordering using a partly matched ingredient list.
            return metadata.stream().map(field -> {
                var match = visible.stream().filter(line -> equivalent(field.text(), line.text())).findFirst();
                if (match.isPresent()) return new Line(field.text(), match.get().group() != null ? match.get().group() : field.group());
                return visible.stream().filter(line -> sameWords(field.text(), line.text())).findFirst()
                        .map(line -> new Line(limit(line.text(), 1200) + " / " + limit(field.text(), 1200),
                                line.group(), true)).orElse(field);
            }).toList();
        }
        if (matched.isEmpty()) return metadata;
        if (ingredients) {
            visible.stream().filter(line -> !matchedVisible.contains(line)
                            && metadata.stream().noneMatch(field -> sameWords(field.text(), line.text())))
                    .limit(8).forEach(line -> warnings.add("Ekstra linje i ingredienslisten: " + limit(line.text(), 360)));
        }
        // For instructions use the structured order if some visible steps cannot be aligned.
        if (matched.size() < metadata.size()) return metadata.stream().map(field -> visible.stream()
                .filter(line -> equivalent(field.text(), line.text())).findFirst()
                .map(line -> new Line(line.text(), line.group() != null ? line.group() : field.group()))
                .orElse(field)).toList();
        return ordered;
    }

    static Integer servingCount(String label) {
        var numeric = SERVINGS.matcher(label);
        if (numeric.find()) return Integer.parseInt(numeric.group(1) != null ? numeric.group(1) : numeric.group(2));
        var spoken = SPOKEN_SERVINGS.matcher(label);
        return spoken.find() ? SPOKEN_COUNTS.get(spoken.group(1).toLowerCase(Locale.ROOT)) : null;
    }
    static boolean isOptional(String text) { return OPTIONAL.matcher(text).find(); }
    static boolean startsOptional(String text) { return OPTIONAL.matcher(text).lookingAt(); }
    private static String label(Element e) { return text(e).replaceFirst("\\s*:\\s*$", ""); }
    private static int level(Element e) { return HEADING.matcher(e.tagName()).matches() ? e.tagName().charAt(1) - '0' : 3; }
    private static String scalar(JsonNode node) { return node.isTextual() || node.isNumber() ? limit(Jsoup.parseBodyFragment(limit(node.asText(), 4000)).text(), 4000) : ""; }
    private static String text(Element e) { return limit(e.text().strip(), 4000); }
    static String limit(String value, int max) { return value.length() <= max ? value : value.substring(0, max); }
    private static String key(String s) { return Normalizer.normalize(s, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", ""); }
    private static boolean equivalent(String a, String b) {
        String x = key(a), y = key(b);
        return !x.isBlank() && (x.equals(y) || Math.min(x.length(), y.length()) >= 24
                && (x.startsWith(y) || y.startsWith(x)));
    }
    private static boolean sameWords(String a, String b) {
        String x = key(a.replaceAll("[\\d¼½¾⅓⅔⅛]+", ""));
        String y = key(b.replaceAll("[\\d¼½¾⅓⅔⅛]+", ""));
        return !x.isBlank() && x.equals(y);
    }
}
