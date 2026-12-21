package com.xmu.rbac3.blackbox.role02;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=structured", "spring.data.redis.database=4"})
class Role02StructuredBlackBoxTest extends Role02ContractSupport {
}
