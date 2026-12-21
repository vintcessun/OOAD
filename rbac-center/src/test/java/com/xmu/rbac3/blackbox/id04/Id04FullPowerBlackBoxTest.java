package com.xmu.rbac3.blackbox.id04;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=fullpower", "spring.data.redis.database=6"})
class Id04FullPowerBlackBoxTest extends Id04ContractSupport {
}
