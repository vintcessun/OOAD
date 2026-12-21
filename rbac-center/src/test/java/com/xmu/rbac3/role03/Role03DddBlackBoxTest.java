package com.xmu.rbac3.role03;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=ddd", "spring.data.redis.database=5"})
class Role03DddBlackBoxTest extends Role03ContractSupport {
}
