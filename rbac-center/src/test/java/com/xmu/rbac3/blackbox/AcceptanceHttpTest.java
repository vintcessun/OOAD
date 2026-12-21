package com.xmu.rbac3.blackbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xmu.rbac3.TestInfraInitializer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Common HTTP fixtures for the numbered acceptance cases. Tests observe HTTP responses and read back state. */
@SpringBootTest(properties = {
    "app.backend-strategy=${rbac3.blackbox.strategy:ddd}",
    "spring.data.redis.database=4",
    "spring.datasource.url=jdbc:h2:mem:rbac3_acceptance;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
@ContextConfiguration(initializers = TestInfraInitializer.class)
public abstract class AcceptanceHttpTest {

    protected static final String CENTER = "rbac-center";
    protected static final String COURSE = "course-project-management";
    protected static final String INITIAL_PASSWORD = "QaBlackBox!2026";
    protected static final String USERS = "/api/v1/users";
    protected static final String DEPARTMENTS = "/api/v1/departments";
    protected static final String SYSTEMS = "/api/v1/systems";
    protected static final String ROLES = "/api/v1/roles";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;

    protected record Response(int status, JsonNode body, String etag, String traceId) {
        public JsonNode data() { return body.path("data"); }
        public String errorCode() {
            return body.path("error").path("code").asText(body.path("code").asText());
        }
        public Response expectStatus(int expected) {
            assertThat(status).as("HTTP response %s", body).isEqualTo(expected);
            return this;
        }
        public Response expectError(int expectedStatus, String expectedCode) {
            expectStatus(expectedStatus);
            assertThat(errorCode()).as("error code").isEqualTo(expectedCode);
            return this;
        }
    }

    protected Response getAs(String token, String path) throws Exception {
        return request(token, get(path), null);
    }

    protected Response postAs(String token, String path, Object body) throws Exception {
        return request(token, post(path), body);
    }

    protected Response putAs(String token, String path, Object body) throws Exception {
        return request(token, put(path), body);
    }

    protected Response deleteAs(String token, String path) throws Exception {
        return request(token, delete(path), null);
    }

    protected Response replaceGrants(String token, String system, long roleId, String etag, List<Long> nodes)
            throws Exception {
        var request = put(grantPath(roleId, system));
        if (etag != null) request.header(HttpHeaders.IF_MATCH, etag);
        return request(token, request, Map.of("uiResourceIds", nodes));
    }

    private Response request(String token, MockHttpServletRequestBuilder request, Object payload) throws Exception {
        if (token != null) request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        if (payload != null) request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(payload));
        var response = mvc.perform(request).andReturn().getResponse();
        byte[] content = response.getContentAsByteArray();
        return new Response(response.getStatus(), content.length == 0 ? json.nullNode() : json.readTree(content),
                response.getHeader(HttpHeaders.ETAG), response.getHeader("X-Trace-Id"));
    }

    protected Response loginResult(String username, String password, String system) throws Exception {
        return postAs(null, "/auth/login", Map.of("username", username, "password", password, "systemCode", system));
    }

    protected String login(String username, String password, String system) throws Exception {
        String token = loginResult(username, password, system).expectStatus(200).body().path("accessToken").asText();
        assertThat(token).isNotBlank();
        return token;
    }

    protected String admin() throws Exception {
        return login("admin", "Rbac3@2026", CENTER);
    }

    protected long rootDepartment(String admin) throws Exception {
        for (JsonNode node : getAs(admin, DEPARTMENTS + "/tree").expectStatus(200).data()) {
            if (node.path("parentId").isNull()) return node.path("id").asLong();
        }
        throw new AssertionError("未找到根部门");
    }

    protected JsonNode department(String admin, long parent, String code) throws Exception {
        return postAs(admin, DEPARTMENTS, Map.of("code", code, "name", code, "parentId", parent)).expectStatus(201).data();
    }

    protected JsonNode user(String admin, String username, long department) throws Exception {
        return postAs(admin, USERS, Map.of("username", username, "name", username, "departmentId", department,
                "initialPassword", INITIAL_PASSWORD, "mustChangePassword", false)).expectStatus(201).data();
    }

    protected JsonNode role(String admin, String code) throws Exception {
        return postAs(admin, ROLES, Map.of("code", code, "name", code)).expectStatus(201).data();
    }

    protected void assign(String admin, long userId, Long... roles) throws Exception {
        putAs(admin, USERS + "/" + userId + "/roles", Map.of("roleIds", List.of(roles))).expectStatus(200);
    }

    protected JsonNode system(String admin, String code) throws Exception {
        return postAs(admin, SYSTEMS, Map.of("code", code, "name", code)).expectStatus(201).data();
    }

    protected JsonNode ui(String admin, String system, long parent, String code, String type) throws Exception {
        return postAs(admin, SYSTEMS + "/" + system + "/ui-resources",
                Map.of("parentId", parent, "code", code, "type", type, "labelZh", code)).expectStatus(201).data();
    }

    protected JsonNode catalog(String admin, String system) throws Exception {
        return getAs(admin, SYSTEMS + "/" + system + "/resource-catalog").expectStatus(200).data();
    }

    protected String grantPath(long roleId, String system) {
        return ROLES + "/" + roleId + "/grants/" + system;
    }

    protected void grant(String admin, long roleId, String system, String... codes) throws Exception {
        JsonNode nodes = catalog(admin, system).path("uiNodes");
        List<Long> ids = new ArrayList<>();
        for (String code : codes) ids.add(id(find(nodes, "code", code)));
        String etag = getAs(admin, grantPath(roleId, system)).expectStatus(200).etag();
        assertThat(etag).isNotBlank();
        replaceGrants(admin, system, roleId, etag, ids).expectStatus(200);
    }

    protected static long id(JsonNode node) {
        long id = node.path("id").asLong();
        assertThat(id).as("id in %s", node).isPositive();
        return id;
    }

    protected static long version(JsonNode node) {
        assertThat(node.path("version").isIntegralNumber()).as("version in %s", node).isTrue();
        return node.path("version").asLong();
    }

    protected static JsonNode find(JsonNode nodes, String field, String value) {
        for (JsonNode node : nodes) {
            if (value.equals(node.path(field).asText())) return node;
        }
        throw new AssertionError("未找到 " + field + "=" + value + " in " + nodes);
    }

    protected static List<String> values(JsonNode nodes, String field) {
        List<String> result = new ArrayList<>();
        for (JsonNode node : nodes) result.add(node.path(field).asText());
        return result;
    }
}
