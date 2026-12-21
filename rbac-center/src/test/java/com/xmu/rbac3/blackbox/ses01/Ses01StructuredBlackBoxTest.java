package com.xmu.rbac3.blackbox.ses01;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=structured", "spring.data.redis.database=4"})
class Ses01StructuredBlackBoxTest extends Ses01ContractSupport {
}
