package com.xmu.rbac3.blackbox.ext02;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=ddd", "spring.data.redis.database=5"})
class Ext02DddBlackBoxTest extends Ext02ContractSupport {
}
