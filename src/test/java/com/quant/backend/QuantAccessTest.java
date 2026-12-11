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
        "quant.jwt.secret=${random.uuid}${random.uuid}", "quant.admin.emails=reserved@example.test"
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
}
