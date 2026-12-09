package com.xmu.rbac3;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 多线程并发写偏序（Write Skew）防护测试：
 * 同时并发提交方向相反的两条角色继承边 {@code COURSE_SUBMITTER -> student} 与 {@code student -> COURSE_SUBMITTER}，
 * 验证 {@code sys_grant_version} L3 作用域协调悲观锁确保严格 1 笔成功（201）、1 笔因成环被阻断（409），绝不产生有向环！
 */
@SpringBootTest(properties = {
    "app.backend-strategy=ddd",
    "spring.datasource.url=jdbc:h2:mem:rbac3_concurrency;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
@ContextConfiguration(initializers = TestInfraInitializer.class)
class ConcurrencyWriteSkewTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void concurrentOppositeInheritanceEdges_strictlyOneSucceedsAndOneFailsWithRoleCycle() throws Exception {
        MvcResult loginRes = mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"Rbac3@2026\",\"systemCode\":\"rbac-center\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String adminToken = objectMapper.readTree(loginRes.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .get("accessToken").asText();

        Long roleA = jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code = 'COURSE_SUBMITTER'", Long.class);
        Long roleB = jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code = 'student'", Long.class);

        CountDownLatch readyLatch = new CountDownLatch(2);
        CountDownLatch startGun = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);

        Callable<Integer> addAToB = () -> {
            readyLatch.countDown();
            startGun.await(5, TimeUnit.SECONDS);
            return mockMvc.perform(post("/api/v1/role-hierarchy/edges")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"seniorRoleId\":" + roleA + ",\"juniorRoleId\":" + roleB + "}"))
                    .andReturn()
                    .getResponse()
                    .getStatus();
        };

        Callable<Integer> addBToA = () -> {
            readyLatch.countDown();
            startGun.await(5, TimeUnit.SECONDS);
            return mockMvc.perform(post("/api/v1/role-hierarchy/edges")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"seniorRoleId\":" + roleB + ",\"juniorRoleId\":" + roleA + "}"))
                    .andReturn()
                    .getResponse()
                    .getStatus();
        };

        try {
            Future<Integer> f1 = pool.submit(addAToB);
            Future<Integer> f2 = pool.submit(addBToA);
            assertThat(readyLatch.await(5, TimeUnit.SECONDS)).isTrue();
            startGun.countDown();

            int status1 = f1.get(15, TimeUnit.SECONDS);
            int status2 = f2.get(15, TimeUnit.SECONDS);
            assertThat(List.of(status1, status2)).containsExactlyInAnyOrder(201, 409);

            Integer storedBetweenPair = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM sys_role_hierarchy WHERE (senior_role_id = ? AND junior_role_id = ?) "
                            + "OR (senior_role_id = ? AND junior_role_id = ?)",
                    Integer.class, roleA, roleB, roleB, roleA);
            assertThat(storedBetweenPair).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }
}
