package com.xmu.rbac3.blackbox.con02;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=ddd", "spring.data.redis.database=5"})
class Con02DddBlackBoxTest extends Con02ContractSupport {
}
