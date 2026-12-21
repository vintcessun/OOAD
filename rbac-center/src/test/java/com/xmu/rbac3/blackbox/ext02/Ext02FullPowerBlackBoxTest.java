package com.xmu.rbac3.blackbox.ext02;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=fullpower", "spring.data.redis.database=6"})
class Ext02FullPowerBlackBoxTest extends Ext02ContractSupport {
}
