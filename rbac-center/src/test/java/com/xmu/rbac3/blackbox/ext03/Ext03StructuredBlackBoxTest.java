package com.xmu.rbac3.blackbox.ext03;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=structured", "spring.data.redis.database=4"})
class Ext03StructuredBlackBoxTest extends Ext03ContractSupport {
}
