package com.xmu.rbac3.blackbox.org02;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=ddd", "spring.data.redis.database=5"})
class Org02DddBlackBoxTest extends Org02ContractSupport {
}
