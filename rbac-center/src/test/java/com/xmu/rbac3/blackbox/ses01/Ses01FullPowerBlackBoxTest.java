package com.xmu.rbac3.blackbox.ses01;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=fullpower", "spring.data.redis.database=6"})
class Ses01FullPowerBlackBoxTest extends Ses01ContractSupport {
}
