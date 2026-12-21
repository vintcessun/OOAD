package com.xmu.rbac3.blackbox.id03;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=ddd", "spring.data.redis.database=5"})
class Id03DddBlackBoxTest extends Id03ContractSupport {
}
