package com.xmu.rbac3.blackbox.id05;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=structured", "spring.data.redis.database=4"})
class Id05StructuredBlackBoxTest extends Id05ContractSupport {
}
