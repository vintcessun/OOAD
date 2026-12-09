package com.xmu.rbac3;

import org.springframework.boot.test.context.SpringBootTest;

/** 范式一（{@code structured} 结构化设计）全链路等价契约验证。 */
@SpringBootTest(properties = {
    "app.backend-strategy=structured",
    "spring.datasource.url=jdbc:h2:mem:rbac3_structured;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
class StructuredEquivalenceContractTest extends AbstractThreeParadigmEquivalenceContractTest {

    @Override
    protected String expectedStrategyName() {
        return "structured";
    }
}
