package com.xmu.rbac3.blackbox.res02;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=structured", "spring.data.redis.database=4"})
class Res02StructuredBlackBoxTest extends Res02ContractSupport {
}
