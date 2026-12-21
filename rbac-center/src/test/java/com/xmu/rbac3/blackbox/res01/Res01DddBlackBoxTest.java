package com.xmu.rbac3.blackbox.res01;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=ddd", "spring.data.redis.database=5"})
class Res01DddBlackBoxTest extends Res01ContractSupport {
}
