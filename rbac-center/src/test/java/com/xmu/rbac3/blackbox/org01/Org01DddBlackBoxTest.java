package com.xmu.rbac3.blackbox.org01;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=ddd", "spring.data.redis.database=5"})
class Org01DddBlackBoxTest extends Org01ContractSupport {
}
