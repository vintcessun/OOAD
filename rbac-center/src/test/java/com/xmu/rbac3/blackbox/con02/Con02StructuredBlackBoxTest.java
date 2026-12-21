package com.xmu.rbac3.blackbox.con02;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=structured", "spring.data.redis.database=4"})
class Con02StructuredBlackBoxTest extends Con02ContractSupport {
}
