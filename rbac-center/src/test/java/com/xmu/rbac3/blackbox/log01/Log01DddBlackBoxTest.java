package com.xmu.rbac3.blackbox.log01;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=ddd", "spring.data.redis.database=5"})
class Log01DddBlackBoxTest extends Log01ContractSupport {
}
