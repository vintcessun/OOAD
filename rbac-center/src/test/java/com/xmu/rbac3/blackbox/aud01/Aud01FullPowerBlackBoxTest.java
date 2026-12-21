package com.xmu.rbac3.blackbox.aud01;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=fullpower", "spring.data.redis.database=6"})
class Aud01FullPowerBlackBoxTest extends Aud01ContractSupport {
}
