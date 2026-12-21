package com.xmu.rbac3.blackbox.con01;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=ddd", "spring.data.redis.database=5"})
class Con01DddBlackBoxTest extends Con01ContractSupport {
}
