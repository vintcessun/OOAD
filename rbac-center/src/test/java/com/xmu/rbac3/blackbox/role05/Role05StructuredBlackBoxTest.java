package com.xmu.rbac3.blackbox.role05;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=structured", "spring.data.redis.database=4"})
class Role05StructuredBlackBoxTest extends Role05ContractSupport {
}
