package com.xmu.rbac3.ext01;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=structured", "spring.data.redis.database=4"})
class Ext01StructuredBlackBoxTest extends Ext01ContractSupport {
}
