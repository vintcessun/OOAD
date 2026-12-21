package com.xmu.rbac3.blackbox.authz01;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=structured", "spring.data.redis.database=4"})
class Authz01StructuredBlackBoxTest extends Authz01ContractSupport {
}
