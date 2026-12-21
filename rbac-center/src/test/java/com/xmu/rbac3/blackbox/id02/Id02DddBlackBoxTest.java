package com.xmu.rbac3.blackbox.id02;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=ddd", "spring.data.redis.database=5"})
class Id02DddBlackBoxTest extends Id02ContractSupport {
}
