package com.xmu.rbac3.blackbox.id01;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=ddd", "spring.data.redis.database=5"})
class Id01DddBlackBoxTest extends Id01ContractSupport {
}
