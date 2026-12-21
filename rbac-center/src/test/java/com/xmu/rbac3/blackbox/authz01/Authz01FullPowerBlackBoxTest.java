package com.xmu.rbac3.blackbox.authz01;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=fullpower", "spring.data.redis.database=6"})
class Authz01FullPowerBlackBoxTest extends Authz01ContractSupport {
}
