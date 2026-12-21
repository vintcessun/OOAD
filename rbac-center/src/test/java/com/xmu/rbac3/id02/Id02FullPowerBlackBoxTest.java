package com.xmu.rbac3.id02;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=fullpower", "spring.data.redis.database=6"})
class Id02FullPowerBlackBoxTest extends Id02ContractSupport {
}
