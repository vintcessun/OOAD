package com.xmu.rbac3.blackbox.res02;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=fullpower", "spring.data.redis.database=6"})
class Res02FullPowerBlackBoxTest extends Res02ContractSupport {
}
