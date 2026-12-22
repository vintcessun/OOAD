package com.xmu.rbac3.role02;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import com.xmu.rbac3.shared.ConcurrentWriteSupport;

class Role02GrantVersionConcurrencyTest extends ConcurrentWriteSupport {

    @Test
    void concurrentRoleGrantReplacementWithSameEtagPreservesTheFirstCommit() throws Exception {
        String first = login("admin", "Rbac3@2026");
        String second = login("admin", "Rbac3@2026");
        long role = createRole(first, "QA_RACE_GRANT_REPLACE", "并发替换角色授权");
        String system = "qa-race-grant";
        var registration = performJsonPost("/api/v1/systems", first,
                "{\"code\":\"qa-race-grant\",\"name\":\"授权并发测试\"}");
        assertThat(registration.status()).isEqualTo(201);
        var catalog = mockMvc.perform(get("/api/v1/systems/" + system + "/resource-catalog")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + first))
                .andExpect(status().isOk()).andReturn();
        long login = objectMapper.readTree(catalog.getResponse().getContentAsByteArray())
                .path("data").path("uiNodes").get(0).path("id").asLong();
        var extra = performJsonPost("/api/v1/systems/" + system + "/ui-resources", first,
                """
                {"parentId":%d,"type":"MENU","code":"REPORTS","labelZh":"报表"}
                """.formatted(login));
        assertThat(extra.status()).isEqualTo(201);
        long reports = objectMapper.readTree(extra.body()).path("data").path("id").asLong();

        String version = fetchRoleGrantEtag(first, role, system);
        assertThat(fetchRoleGrantEtag(second, role, system)).isEqualTo(version);
        String path = "/api/v1/roles/" + role + "/grants/" + system;
        var outcomes = runTwoThreadRace(
                () -> performJsonPutWithIfMatch(path, first, version, "{\"uiResourceIds\":[" + login + "]}"),
                () -> performJsonPutWithIfMatch(path, second, version, "{\"uiResourceIds\":[" + login + "," + reports + "]}"));
        assertThat(outcomes).extracting(RaceHttpOutcome::status).containsExactlyInAnyOrder(200, 412);
        var winner = outcomes.stream().filter(o -> o.status() == 200).findFirst().orElseThrow();
        var loser = outcomes.stream().filter(o -> o.status() == 412).findFirst().orElseThrow();
        assertThat(objectMapper.readTree(loser.body()).path("error").path("code").asText())
                .isEqualTo("PRECONDITION_FAILED");
        var read = mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + first))
                .andExpect(status().isOk()).andReturn();
        assertThat(read.getResponse().getHeader(HttpHeaders.ETAG)).isNotBlank().isNotEqualTo(version);
        assertThat(objectMapper.readTree(read.getResponse().getContentAsByteArray()).path("data").path("directUiResourceIds"))
                .isEqualTo(objectMapper.readTree(winner.body()).path("data").path("directUiResourceIds"));
    }
}
