package com.xmu.rbac3.blackbox.log01;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=fullpower", "spring.data.redis.database=6"})
class Log01FullPowerBlackBoxTest extends Log01ContractSupport {
}
