package com.xmu.rbac3.blackbox.id06;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=structured", "spring.data.redis.database=4"})
class Id06StructuredBlackBoxTest extends Id06ContractSupport {
}
