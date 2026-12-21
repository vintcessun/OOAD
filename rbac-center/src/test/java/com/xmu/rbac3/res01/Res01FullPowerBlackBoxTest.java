package com.xmu.rbac3.res01;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=fullpower", "spring.data.redis.database=6"})
class Res01FullPowerBlackBoxTest extends Res01ContractSupport {
}
