package com.xmu.rbac3.blackbox.ext03;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=fullpower", "spring.data.redis.database=6"})
class Ext03FullPowerBlackBoxTest extends Ext03ContractSupport {
}
