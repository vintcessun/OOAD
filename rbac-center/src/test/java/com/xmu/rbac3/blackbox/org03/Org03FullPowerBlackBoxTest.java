package com.xmu.rbac3.blackbox.org03;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=fullpower", "spring.data.redis.database=6"})
class Org03FullPowerBlackBoxTest extends Org03ContractSupport {
}
