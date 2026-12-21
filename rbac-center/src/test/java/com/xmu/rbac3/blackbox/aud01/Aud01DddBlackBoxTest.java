package com.xmu.rbac3.blackbox.aud01;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=ddd", "spring.data.redis.database=5"})
class Aud01DddBlackBoxTest extends Aud01ContractSupport {
}
