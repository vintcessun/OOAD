package com.xmu.rbac3;

import org.springframework.boot.test.context.SpringBootTest;

/** 范式三（{@code fullpower} 邱明老师满血领域模型，Servlet MVC 平面）全链路等价契约验证。 */
@SpringBootTest(properties = {
    "app.backend-strategy=fullpower",
    "spring.datasource.url=jdbc:h2:mem:rbac3_fullpower_mvc;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
class FullPowerMvcChain1And2ContractTest extends AbstractThreeParadigmEquivalenceContractTest {

    @Override
    protected String expectedStrategyName() {
        return "fullpower";
    }
}
