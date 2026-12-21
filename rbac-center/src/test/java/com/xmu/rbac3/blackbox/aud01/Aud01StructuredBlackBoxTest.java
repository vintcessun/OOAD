package com.xmu.rbac3.blackbox.aud01;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=structured", "spring.data.redis.database=4"})
class Aud01StructuredBlackBoxTest extends Aud01ContractSupport {
}
