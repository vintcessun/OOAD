package com.xmu.rbac3.blackbox.id03;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=fullpower", "spring.data.redis.database=6"})
class Id03FullPowerBlackBoxTest extends Id03ContractSupport {
}
