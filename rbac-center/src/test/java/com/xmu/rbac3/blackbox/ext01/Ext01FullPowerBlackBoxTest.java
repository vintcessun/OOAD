package com.xmu.rbac3.blackbox.ext01;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=fullpower", "spring.data.redis.database=6"})
class Ext01FullPowerBlackBoxTest extends Ext01ContractSupport {
}
