package com.xmu.rbac3.blackbox.org03;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=structured", "spring.data.redis.database=4"})
class Org03StructuredBlackBoxTest extends Org03ContractSupport {
}
