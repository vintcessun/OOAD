package com.xmu.rbac3.blackbox.res02;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=ddd", "spring.data.redis.database=5"})
class Res02DddBlackBoxTest extends Res02ContractSupport {
}
