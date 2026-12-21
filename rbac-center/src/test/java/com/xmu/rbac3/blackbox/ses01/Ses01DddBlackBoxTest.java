package com.xmu.rbac3.blackbox.ses01;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=ddd", "spring.data.redis.database=5"})
class Ses01DddBlackBoxTest extends Ses01ContractSupport {
}
