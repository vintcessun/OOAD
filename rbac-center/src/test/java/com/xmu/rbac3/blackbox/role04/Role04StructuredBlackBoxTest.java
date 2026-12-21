package com.xmu.rbac3.blackbox.role04;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=structured", "spring.data.redis.database=4"})
class Role04StructuredBlackBoxTest extends Role04ContractSupport {
}
