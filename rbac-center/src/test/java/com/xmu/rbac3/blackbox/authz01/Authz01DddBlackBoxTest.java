package com.xmu.rbac3.blackbox.authz01;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=ddd", "spring.data.redis.database=5"})
class Authz01DddBlackBoxTest extends Authz01ContractSupport {
}
