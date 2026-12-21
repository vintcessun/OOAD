package com.xmu.rbac3.blackbox.org04;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=structured", "spring.data.redis.database=4"})
class Org04StructuredBlackBoxTest extends Org04ContractSupport {
}
