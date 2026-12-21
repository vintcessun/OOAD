package com.xmu.rbac3.blackbox.id03;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=structured", "spring.data.redis.database=4"})
class Id03StructuredBlackBoxTest extends Id03ContractSupport {
}
