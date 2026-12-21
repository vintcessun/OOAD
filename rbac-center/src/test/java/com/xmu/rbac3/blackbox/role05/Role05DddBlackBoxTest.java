package com.xmu.rbac3.blackbox.role05;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=ddd", "spring.data.redis.database=5"})
class Role05DddBlackBoxTest extends Role05ContractSupport {
}
