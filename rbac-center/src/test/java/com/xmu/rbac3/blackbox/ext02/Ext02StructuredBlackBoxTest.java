package com.xmu.rbac3.blackbox.ext02;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=structured", "spring.data.redis.database=4"})
class Ext02StructuredBlackBoxTest extends Ext02ContractSupport {
}
