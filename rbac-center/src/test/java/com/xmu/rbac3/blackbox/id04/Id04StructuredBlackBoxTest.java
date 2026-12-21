package com.xmu.rbac3.blackbox.id04;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=structured", "spring.data.redis.database=4"})
class Id04StructuredBlackBoxTest extends Id04ContractSupport {
}
