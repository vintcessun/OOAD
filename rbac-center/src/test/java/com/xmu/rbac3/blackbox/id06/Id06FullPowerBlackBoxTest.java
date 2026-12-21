package com.xmu.rbac3.blackbox.id06;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=fullpower", "spring.data.redis.database=6"})
class Id06FullPowerBlackBoxTest extends Id06ContractSupport {
}
