package com.xmu.rbac3.blackbox.role01;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=ddd", "spring.data.redis.database=5"})
class Role01DddBlackBoxTest extends Role01ContractSupport {
}
