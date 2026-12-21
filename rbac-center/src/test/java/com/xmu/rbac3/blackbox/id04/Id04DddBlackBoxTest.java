package com.xmu.rbac3.blackbox.id04;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=ddd", "spring.data.redis.database=5"})
class Id04DddBlackBoxTest extends Id04ContractSupport {
}
