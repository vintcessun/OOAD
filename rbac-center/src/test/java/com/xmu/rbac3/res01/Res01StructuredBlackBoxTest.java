package com.xmu.rbac3.res01;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=structured", "spring.data.redis.database=4"})
class Res01StructuredBlackBoxTest extends Res01ContractSupport {
}
