package com.xmu.rbac3.blackbox.org02;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=fullpower", "spring.data.redis.database=6"})
class Org02FullPowerBlackBoxTest extends Org02ContractSupport {
}
