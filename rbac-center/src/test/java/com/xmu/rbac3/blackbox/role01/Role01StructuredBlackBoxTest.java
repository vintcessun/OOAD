package com.xmu.rbac3.blackbox.role01;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=structured", "spring.data.redis.database=4"})
class Role01StructuredBlackBoxTest extends Role01ContractSupport {
}
