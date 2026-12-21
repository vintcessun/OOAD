package com.xmu.rbac3.blackbox.log01;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=structured", "spring.data.redis.database=4"})
class Log01StructuredBlackBoxTest extends Log01ContractSupport {
}
