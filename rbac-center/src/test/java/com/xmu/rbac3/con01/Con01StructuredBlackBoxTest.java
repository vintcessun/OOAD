package com.xmu.rbac3.con01;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=structured", "spring.data.redis.database=4"})
class Con01StructuredBlackBoxTest extends Con01ContractSupport {
}
