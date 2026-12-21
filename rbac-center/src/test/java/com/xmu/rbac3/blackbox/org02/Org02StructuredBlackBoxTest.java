package com.xmu.rbac3.blackbox.org02;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=structured", "spring.data.redis.database=4"})
class Org02StructuredBlackBoxTest extends Org02ContractSupport {
}
