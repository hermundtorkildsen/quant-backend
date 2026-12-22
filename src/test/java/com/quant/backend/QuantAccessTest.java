package com.quant.backend;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.quant.backend.auth.JwtService;
import com.quant.backend.auth.UserJpaRepository;
import com.quant.backend.ai.ClaudeClient;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.Date;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.mockito.Mockito.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:audit;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop", "spring.flyway.enabled=false",
        "quant.jwt.secret=${random.uuid}${random.uuid}", "quant.admin.emails=reserved@example.test",
        "quant.imports.account-per-minute=10", "quant.imports.account-per-day=100"
})
@AutoConfigureMockMvc(printOnlyOnFailure = false, print = org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint.NONE)
@Transactional
@org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
class QuantAccessTest {
    @Autowired MockMvc api;
    @Autowired ObjectMapper json;
    @Autowired JwtService jwt;
    @Autowired UserJpaRepository users;
    @MockBean ClaudeClient ai;
    final String password = UUID.randomUUID().toString();
    final String root = "/api/recipes";

    JsonNode call(String method, String path, String auth, Object body, int code) throws Exception {
        var request = request(HttpMethod.valueOf(method), path);
        if (auth != null) request.header("Authorization", auth);
        if (body != null) request.contentType("application/json").content(json.writeValueAsBytes(body));
        var response = api.perform(request).andExpect(status().is(code)).andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray());
    }

    Map<String,String> credentials(String name) {
        return Map.of("username", name, "email", name+"@example.test", "password", password);
    }

    String register(String name) throws Exception {
        return "Bearer " + call("POST", "/api/auth/register", null, credentials(name), 200).get("token").asText();
    }

    @Test void onlyPublicLivenessAndAuthenticationAreAllowed() throws Exception {
        var health = call("GET", "/api/health", null, null, 200);
        assertEquals("ok", health.path("status").asText());
        assertEquals(2, health.size());
        for (String path : new String[]{"/api/users/me", root, "/api/shares/inbox",
                "/api/shares/inbox/count", "/api/health/private"}) {
            call("GET", path, null, null, 401);
        }
        for (String path : new String[]{"/api/health", root, root + "/import-text", root + "/import-image",
                root + "/import-file", root + "/x/share", "/api/shares/x/accept", "/api/shares/x/decline",
                "/api/debug/parse-test", "/api/debug/parse-recipe"}) {
            call("POST", path, null, Map.of(), 401);
        }
        call("DELETE", "/debug/users/random", null, null, 401);
        call("DELETE", root + "/x", null, null, 401);
        call("PUT", root + "/x/pin", null, Map.of(), 401);
        assertEquals(0, users.count());
        verifyNoInteractions(ai);
    }

    @Test void rejectsInvalidSigningConfigurationWithoutEchoingIt() {
        for (String secret : new String[]{"", "test-only", " ".repeat(64), "a".repeat(64), "trailing ".repeat(8)}) {
            var error = assertThrows(IllegalStateException.class, () -> new JwtService(secret, "quant", 60));
            if (!secret.isBlank()) assertFalse(error.getMessage().contains(secret));
        }
        assertThrows(IllegalStateException.class, () -> new JwtService(password, "", 60));
        assertThrows(IllegalStateException.class, () -> new JwtService(password, "quant", 0));
    }

    @Test void signedClaimsMustMatchAccountIssuerAndCurrentKey() throws Exception {
        String original = register("alice");
        var user = users.findByUsername("alice").orElseThrow();
        var rotated = new JwtService(UUID.randomUUID().toString(), jwt.getIssuer(), 60);
        call("GET", root, "Bearer " + rotated.createToken(user.getId(), user.getEmail()), null, 401);
        call("GET", root, "Bearer " + jwt.createToken(user.getId(), "another@example.test"), null, 401);
        String wrongIssuer = Jwts.builder().issuer("other").subject(user.getId()).claim("email", user.getEmail())
                .expiration(new Date(System.currentTimeMillis() + 60000)).signWith(jwt.getKey()).compact();
        call("GET", root, "Bearer " + wrongIssuer, null, 401);
        call("GET", root, original, null, 200);
    }

    @Test void malformedBodiesDoNotEchoInput(org.springframework.boot.test.system.CapturedOutput output) throws Exception {
        var response = api.perform(post(root).header("Authorization", register("alice"))
                .contentType("application/json").content("{\"servings\":\"sensitive-test-marker\"}"))
                .andExpect(status().isBadRequest()).andReturn().getResponse();
        assertFalse(response.getContentAsString().contains("sensitive-test-marker"));
        assertFalse(output.getAll().contains("sensitive-test-marker"));
    }

    @Test void noDefaultAccountOrMaintenanceHandlers(@Autowired org.springframework.context.ApplicationContext context) {
        assertTrue(context.getBeansOfType(org.springframework.security.core.userdetails.UserDetailsService.class).isEmpty());
        var routes = context.getBean("requestMappingHandlerMapping",
                org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping.class);
        assertTrue(routes.getHandlerMethods().keySet().stream()
                .flatMap(mapping -> mapping.getPatternValues().stream())
                .noneMatch(path -> path.startsWith("/debug") || path.startsWith("/api/debug")));
    }

    @Test void allowlistedAccountCanReadButCannotChangeRecipes() throws Exception {
        String owner = register("owner");
        call("POST", root, owner, Map.of("id", "test", "title", "Original"), 200);
        var now = java.time.Instant.now();
        var admin = users.saveAndFlush(new com.quant.backend.auth.UserEntity(UUID.randomUUID().toString(),
                "reader", "reserved@example.test", "unused", now, now));
        String token = "Bearer " + jwt.createToken(admin.getId(), admin.getEmail());
        assertTrue(call("GET", "/api/users/me", token, null, 200).path("admin").asBoolean());
        call("GET", root + "/test", token, null, 200);
        call("POST", root, token, Map.of("id", "test", "title", "Modified"), 403);
        call("POST", root + "/import-url", token, Map.of("url", "invalid"), 400);
        call("POST", root + "/import-url/confirm", token,
                Map.of("title", "Fixture", "metadata", Map.of("source_url", "https://recipe.example/")), 403);
        call("DELETE", root + "/test", token, null, 403);
        call("PUT", root + "/test/pin", token, Map.of("pinned", true), 403);
        call("GET", "/debug/users", token, null, 403);
        assertEquals("Original", call("GET", root + "/test", owner, null, 200).path("title").asText());
    }

    @Test void restrictedRoutesAndSessions() throws Exception {
        String a = register("chef1");
        String ordinary = register("admin");
        assertFalse(call("GET","/api/users/me",ordinary,null,200).get("admin").asBoolean());
        for (String path : new String[]{"/debug/users", "/debug/columns", "/debug/ping", "/h2-console/", "/api/debug/parse-test"}) {
            call("GET", path, null, null, 401);
            call("GET", path, a, null, 403);
        }
        call("POST","/debug/reset-password",null,Map.of(),401);
        call("DELETE","/debug/users/random",a,null,403);
        call("PUT","/debug/users/random/username",null,Map.of(),401);
        call("POST","/api/debug/parse-recipe",a,Map.of(),403);
        call("POST","/api/auth/register",null,credentials("reserved"),400);
        call("POST","/api/auth/login",null,credentials("chef1"),200);
        call("POST","/api/auth/login",null,Map.of("email","chef1@example.test"),400);
        call("GET",root,null,null,401);
        call("GET",root,"Bearer invalid",null,401);
        var user=users.findByUsername("chef1").orElseThrow();
        for (Date expiration : new Date[]{null,new Date(1)}) {
            String bad=Jwts.builder().issuer(jwt.getIssuer()).subject(user.getId()).claim("email",user.getEmail())
                    .expiration(expiration).signWith(jwt.getKey()).compact();
            call("GET",root,"Bearer "+bad,null,401);
        }
        users.delete(user);
        call("GET",root,a,null,401);
        verifyNoInteractions(ai);
    }

    @Test void ownerOnlyCrudAndActions() throws Exception {
        String a=register("chef1"), b=register("chef2");
        var create=Map.of("id","batch","title","Original","servings",4,"sharedFromUsername","fake",
                "ingredients",java.util.List.of(Map.of("item","Salt","amount",0.00023,"section","Dough")),
                "steps",java.util.List.of(Map.of("step",1,"instruction","Mix")));
        assertTrue(call("POST",root,a,create,200).path("sharedFromUsername").isNull());
        call("POST",root,b,Map.of("id","batch","title","Other"),404);
        call("GET",root+"/batch",b,null,404);
        call("DELETE",root+"/batch",b,null,404);
        call("POST",root+"/batch/view",b,null,404);
        call("POST",root+"/batch/share",b,Map.of("toUsername","chef1"),404);
        for(String action:new String[]{"favorite","pin","cover-image"}){
            var body=Map.of("favorite",true,"pinned",true,"coverImageId","sample");
            call("PUT",root+"/batch/"+action,b,body,404);
            call("PUT",root+"/batch/"+action,a,body,200);
        }
        assertEquals(0,call("GET",root,b,null,200).size());
        var saved=call("GET",root+"/batch",a,null,200);
        assertTrue(saved.path("favorite").asBoolean());
        assertTrue(saved.path("pinned").asBoolean());
        assertEquals("sample",saved.path("coverImageId").asText());
        assertEquals("Original",saved.path("title").asText());
        assertEquals(0.00023,saved.at("/ingredients/0/amount").asDouble());
        assertEquals("Mix",saved.at("/steps/0/instruction").asText());
        call("POST",root+"/batch/view",a,null,200);
        var edited=call("POST",root,a,Map.of("id","batch","title","Edited"),200);
        assertEquals("sample",edited.path("coverImageId").asText());
        assertEquals(1,edited.path("viewCount").asInt());
        assertFalse(edited.path("lastViewedAt").isNull());
        assertEquals("Edited",call("GET",root+"/batch",a,null,200).get("title").asText());
        call("POST",root,a,Map.of("title","Copy"),200);
        assertEquals(2,call("GET",root,a,null,200).size());
        call("DELETE",root+"/batch",a,null,204);
        call("GET",root+"/batch",a,null,404);
    }

    @Test void inboxIsPrivateAndAcceptanceCopiesOnce() throws Exception {
        String a=register("chef1"), b=register("chef2");
        call("POST",root,a,Map.of("id","original","title","Dinner"),200);
        String send=root+"/original/share", inbox="/api/shares/inbox";
        var target=Map.of("toUsername"," Chef2 ");
        call("POST",send,a,target,200);
        call("POST",send,a,target,409);
        assertEquals(0,call("GET",inbox,a,null,200).size());
        String share="/api/shares/"+call("GET",inbox,b,null,200).at("/0/id").asText();
        call("POST",share+"/accept",a,null,404);
        call("POST",share+"/decline",a,null,404);
        String copy=call("POST",share+"/accept",b,null,200).get("id").asText();
        assertNotEquals("original",copy);
        assertEquals(copy,call("POST",share+"/accept",b,null,200).get("id").asText());
        call("POST",root,b,Map.of("id",copy,"title","Variant","sharedFromUsername","fake"),200);
        assertEquals("chef1",call("GET",root+"/"+copy,b,null,200).path("sharedFromUsername").asText());
        call("GET",root+"/"+copy,a,null,404);
        assertEquals("Dinner",call("GET",root+"/original",a,null,200).path("title").asText());
        call("POST",send,a,target,200);
        String next=call("GET",inbox,b,null,200).at("/0/id").asText();
        call("POST","/api/shares/"+next+"/decline",b,null,200);
        assertEquals(0,call("GET",inbox,b,null,200).size());
    }

    @Test void privateInputDoesNotReachConsole(org.springframework.boot.test.system.CapturedOutput output) throws Exception {
        String a = register("chef1");
        when(ai.complete(anyString())).thenReturn("private-response-sentinel");
        call("POST",root+"/import-text",a,Map.of("text","private-input-sentinel"),422);
        assertFalse(output.getAll().contains("private-input-sentinel"));
        assertFalse(output.getAll().contains("private-response-sentinel"));
    }

    @Test void importBudgetCoversAllRoutesAndIgnoresForwardedIdentity() throws Exception {
        var token = register("budgetuser");
        var requestBody = json.writeValueAsBytes(Map.of("text", "Recipe"));
        for (int i = 0; i < 10; i++) {
            api.perform(post(root+"/import-text").header("Authorization", token)
                    .header("X-Forwarded-For", "192.0.2."+i)
                    .contentType("application/json").content(requestBody))
                    .andExpect(status().isUnprocessableEntity());
        }
        var response = api.perform(multipart(root+"/import-file")
                    .file(new MockMultipartFile("file", "test.txt", "text/plain", new byte[]{1}))
                    .header("Authorization", token).header("X-Forwarded-For", "198.51.100.1"))
                    .andExpect(status().isTooManyRequests()).andReturn().getResponse();
        assertEquals("import_rate_limit", json.readTree(response.getContentAsByteArray()).path("error").asText());
        assertTrue(Integer.parseInt(response.getHeader("Retry-After")) > 0);
        call("POST", root+"/import-url", token, Map.of("url", "https://recipe.example/suppe"), 429);
        var second = register("secondbudget");
        call("POST", root+"/import-text", second, Map.of("text", "Recipe"), 422);
    }

    @Test void importRejectsOversizeAndInvalidSourceBeforeProviderUse() throws Exception {
        var token = register("urltester");
        call("POST", root+"/import-text", token, Map.of("text", "x".repeat(330_000)), 413);
        for (String invalid : new String[]{"file:///recipe", "http://localhost/recipe",
                "http://127.0.0.1/recipe", "https://someone@example.test/recipe"}) {
            call("POST", root+"/import-text", token, Map.of("text", "test", "source_url", invalid), 400);
        }
        verifyNoInteractions(ai);
    }

    @Test void previewsUseFreshIdsAndRejectInvalidInput() throws Exception {
        String a = register("chef1");
        String sample = json.writeValueAsString(Map.of("id","existing","title","Suppe",
                "ingredients",java.util.List.of(Map.of("item","Salt","amount",0.125,"section","Base")),
                "steps",java.util.List.of(Map.of("step",9,"instruction","Bland")),
                "sharedFromUsername","fake"));
        call("POST",root+"/import-text",a,Map.of("text"," "),400);
        call("POST",root+"/import-text",a,Map.of("text","x".repeat(50001)),400);
        api.perform(multipart(root+"/import-image").file(new MockMultipartFile("image","bad.jpg",
                "image/jpeg",new byte[24])).header("Authorization",a)).andExpect(status().is(422));
        api.perform(multipart(root+"/import-file").file(new MockMultipartFile("file","bad.exe",
                "text/plain",new byte[]{1})).header("Authorization",a)).andExpect(status().is(422));
        verifyNoInteractions(ai);
        when(ai.complete(anyString())).thenReturn("broken", "{}", sample);
        call("POST",root+"/import-text",a,Map.of("text","broken"),422);
        call("POST",root+"/import-text",a,Map.of("text","incomplete"),422);
        var preview = call("POST",root+"/import-text",a,Map.of("text","salt","source_url","https://example.test/recipe"),200);
        assertNotEquals("existing",preview.get("id").asText());
        assertTrue(preview.path("sharedFromUsername").isNull());
        assertEquals("Base",preview.at("/ingredients/0/section").asText());
        assertEquals(1,preview.at("/steps/0/step").asInt());
        api.perform(multipart(root+"/import-file").file(new MockMultipartFile("file","sample.txt",
                "text/plain","Bland salt".getBytes())).header("Authorization",a)).andExpect(status().isOk());
        when(ai.completeWithImage(anyString(),any(),eq("image/png"))).thenReturn(sample);
        var image = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(2,2,1),"png",image);
        api.perform(multipart(root+"/import-image").file(new MockMultipartFile("image","image.png",
                "application/octet-stream",image.toByteArray())).header("Authorization",a)).andExpect(status().isOk());
        var doc = new java.io.ByteArrayOutputStream();
        try (var word = new org.apache.poi.xwpf.usermodel.XWPFDocument()) {
            word.createParagraph().createRun().setText("Suppe med salt");
            word.write(doc);
        }
        api.perform(multipart(root+"/import-file").file(new MockMultipartFile("file","suppe.docx",
                "application/octet-stream",doc.toByteArray())).header("Authorization",a)).andExpect(status().isOk());
        assertEquals(0,call("GET",root,a,null,200).size());
        call("POST",root,a,Map.of("title","Bad","ingredients",java.util.List.of(Map.of("amount",-1))),400);
        call("POST",root,a,preview,200);
        assertEquals(1,call("GET",root,a,null,200).size());
    }
    @Test void specialistRecipeSurvivesLegacyEditsAndSharing() throws Exception {
        String owner = register("pizzaowner");
        String receiver = register("pizzareceiver");
        String id = "specialist-pizza";
        var specialist = Map.of(
                "schema", "pizzadeig.recipe", "version", 1,
                "data", Map.of("yeast_grams", 0.00456789012345, "method", "biga"),
                "basis", Map.of("ingredients", java.util.List.of(
                        Map.of("name", "Gjær", "amount", 0.00456789012345, "unit", "g"))));
        var recipe = Map.of("id", id, "title", "Helgepizza", "servings", 4,
                "ingredients", java.util.List.of(
                        Map.of("item", "Gjær", "amount", 0.00456789012345, "unit", "g", "section", "Fordeig")),
                "steps", java.util.List.of(Map.of("step", 1, "instruction", "Bland fordeigen.")),
                "metadata", Map.of("specialist", specialist, "calculator_id", "pizza-transfer-v2:fixture",
                        "import_method", "pizza-transfer"));
        var expected = json.valueToTree(specialist);
        call("POST", root + "/exchange", null, recipe, 401);
        var saved = call("POST", root + "/exchange", owner, recipe, 200);
        assertEquals(expected, saved.at("/metadata/specialist"));
        assertEquals(0.00456789012345, saved.at("/ingredients/0/amount").doubleValue());
        call("GET", root + "/" + id, receiver, null, 404);
        call("POST", root + "/exchange", receiver, recipe, 404);
        var legacy = Map.of("id", id, "title", "Redigert i Mise", "servings", 6,
                "ingredients", java.util.List.of(Map.of("item", "Gjær", "amount", 0.01, "unit", "g")),
                "steps", java.util.List.of(Map.of("step", 1, "instruction", "Ny fremgangsmåte.")));
        assertEquals(expected, call("POST", root, owner, legacy, 200).at("/metadata/specialist"));
        call("POST", root + "/" + id + "/share", owner, Map.of("toUsername", "pizzareceiver"), 200);
        String share = call("GET", "/api/shares/inbox", receiver, null, 200).at("/0/id").asText();
        var copied = call("POST", "/api/shares/" + share + "/accept", receiver, null, 200);
        assertNotEquals(id, copied.path("id").asText());
        assertEquals(expected, copied.at("/metadata/specialist"));
        assertEquals(0.01, copied.at("/ingredients/0/amount").doubleValue());
        assertEquals("Redigert i Mise", copied.path("title").asText());
        call("POST", root + "/exchange", owner, Map.of("title", "No special data"), 400);
        call("POST", root + "/exchange", owner, Map.of("title", "Invalid",
                "metadata", Map.of("specialist", Map.of("schema", "pizzadeig.recipe", "version", 1))), 400);
        verifyNoInteractions(ai);
    }
}
