package com.xmu.rbac3.api;

import org.springframework.boot.test.context.SpringBootTest;

/** 范式二（{@code ddd} 领域驱动设计）全链路等价契约验证。 */
@SpringBootTest(properties = {
    "app.backend-strategy=ddd",
    "spring.data.redis.database=2",
    "spring.datasource.url=jdbc:h2:mem:rbac3_ddd;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
class DddEquivalenceContractTest extends AbstractThreeParadigmEquivalenceContractTest {

    @Override
    protected String expectedStrategyName() {
        return "ddd";
    }
}
