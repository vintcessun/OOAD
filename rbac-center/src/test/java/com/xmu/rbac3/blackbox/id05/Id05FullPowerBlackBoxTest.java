package com.xmu.rbac3.blackbox.id05;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=fullpower", "spring.data.redis.database=6"})
class Id05FullPowerBlackBoxTest extends Id05ContractSupport {
}
