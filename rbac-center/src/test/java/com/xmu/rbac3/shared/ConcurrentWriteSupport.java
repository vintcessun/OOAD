package com.xmu.rbac3.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xmu.rbac3.shared.TestInfraInitializer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** Shared fixtures for tests that race two writes against the same DDD test database. */
@SpringBootTest(properties = {
    "app.backend-strategy=ddd",
    "spring.data.redis.database=7",
    "spring.datasource.url=jdbc:h2:mem:rbac3_concurrency;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
@ContextConfiguration(initializers = TestInfraInitializer.class)
public abstract class ConcurrentWriteSupport {

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected ObjectMapper objectMapper;

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    protected record RaceHttpOutcome(int status, String body) {
    }

    protected String login(String username, String password) throws Exception {
        MvcResult loginRes = mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"" + password
                                + "\",\"systemCode\":\"rbac-center\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(loginRes.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .get("accessToken").asText();
    }

    protected long createRole(String adminToken, String code, String name) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/roles")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\",\"name\":\"" + name + "\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("id").asLong();
    }

    protected long createActiveRootUser(String adminToken, String username, String name) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/users")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username": "%s",
                                  "initialPassword": "Rbac3@2026",
                                  "name": "%s",
                                  "departmentId": 1,
                                  "mustChangePassword": false
                                }
                                """.formatted(username, name)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("id").asLong();
    }

    protected String fetchRoleGrantEtag(String adminToken, long roleId, String systemCode) throws Exception {
        MvcResult res = mockMvc.perform(get("/api/v1/roles/" + roleId + "/grants/" + systemCode)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn();
        return res.getResponse().getHeader(HttpHeaders.ETAG);
    }

    protected void ensureConstraintSwitchEnabled(String adminToken, String systemCode, String category) throws Exception {
        Long sysId = "_global".equals(systemCode) ? 0L : jdbcTemplate.queryForObject(
                "SELECT id FROM sys_system WHERE code = ?", Long.class, systemCode);
        Boolean enabled = jdbcTemplate.queryForObject(
                "SELECT enabled FROM sys_system_constraint_switch WHERE system_id = ? AND category = ?",
                Boolean.class, sysId, category);
        if (Boolean.TRUE.equals(enabled)) {
            return;
        }
        Long version = jdbcTemplate.queryForObject(
                "SELECT version FROM sys_system_constraint_switch WHERE system_id = ? AND category = ?",
                Long.class, sysId, category);
        mockMvc.perform(put("/api/v1/systems/" + sysId + "/constraint-switches/" + category)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"version\":" + version + "}"))
                .andExpect(status().isOk());
    }

    protected RaceHttpOutcome performJsonPost(String path, String bearerToken, String jsonBody) throws Exception {
        MvcResult res = mockMvc.perform(post(path)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bearerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonBody))
                .andReturn();
        return new RaceHttpOutcome(
                res.getResponse().getStatus(), res.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    protected RaceHttpOutcome performJsonPutWithIfMatch(String path, String bearerToken, String ifMatch, String jsonBody)
            throws Exception {
        MvcResult res = mockMvc.perform(put(path)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bearerToken)
                        .header(HttpHeaders.IF_MATCH, ifMatch)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonBody))
                .andReturn();
        return new RaceHttpOutcome(
                res.getResponse().getStatus(), res.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    protected RaceHttpOutcome performDelete(String path, String bearerToken) throws Exception {
        MvcResult res = mockMvc.perform(delete(path)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bearerToken))
                .andReturn();
        return new RaceHttpOutcome(
                res.getResponse().getStatus(), res.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    protected List<RaceHttpOutcome> runTwoThreadRace(
            Callable<RaceHttpOutcome> action1, Callable<RaceHttpOutcome> action2) throws Exception {
        CountDownLatch readyLatch = new CountDownLatch(2);
        CountDownLatch startGun = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<RaceHttpOutcome> f1 = pool.submit(() -> {
                readyLatch.countDown();
                assertThat(startGun.await(5, TimeUnit.SECONDS)).isTrue();
                return action1.call();
            });
            Future<RaceHttpOutcome> f2 = pool.submit(() -> {
                readyLatch.countDown();
                assertThat(startGun.await(5, TimeUnit.SECONDS)).isTrue();
                return action2.call();
            });
            assertThat(readyLatch.await(5, TimeUnit.SECONDS)).isTrue();
            startGun.countDown();
            return List.of(f1.get(20, TimeUnit.SECONDS), f2.get(20, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }
}
