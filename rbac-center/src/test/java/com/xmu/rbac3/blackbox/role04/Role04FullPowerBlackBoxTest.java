package com.xmu.rbac3.blackbox.role04;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=fullpower", "spring.data.redis.database=6"})
class Role04FullPowerBlackBoxTest extends Role04ContractSupport {
}
