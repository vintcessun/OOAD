package com.xmu.rbac3.blackbox.org04;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=fullpower", "spring.data.redis.database=6"})
class Org04FullPowerBlackBoxTest extends Org04ContractSupport {
}
