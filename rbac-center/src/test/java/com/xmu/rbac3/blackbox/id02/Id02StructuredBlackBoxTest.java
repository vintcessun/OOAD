package com.xmu.rbac3.blackbox.id02;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=structured", "spring.data.redis.database=4"})
class Id02StructuredBlackBoxTest extends Id02ContractSupport {
}
