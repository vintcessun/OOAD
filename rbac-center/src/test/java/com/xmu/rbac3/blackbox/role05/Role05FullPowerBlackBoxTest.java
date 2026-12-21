package com.xmu.rbac3.blackbox.role05;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=fullpower", "spring.data.redis.database=6"})
class Role05FullPowerBlackBoxTest extends Role05ContractSupport {
}
