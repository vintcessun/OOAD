package com.xmu.rbac3.blackbox.role02;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=fullpower", "spring.data.redis.database=6"})
class Role02FullPowerBlackBoxTest extends Role02ContractSupport {
}
