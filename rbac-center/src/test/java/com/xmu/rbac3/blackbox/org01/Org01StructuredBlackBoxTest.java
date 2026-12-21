package com.xmu.rbac3.blackbox.org01;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=structured", "spring.data.redis.database=4"})
class Org01StructuredBlackBoxTest extends Org01ContractSupport {
}
