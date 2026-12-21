package com.xmu.rbac3.blackbox.id01;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=structured", "spring.data.redis.database=4"})
class Id01StructuredBlackBoxTest extends Id01ContractSupport {
}
