package com.xmu.rbac3.blackbox.role03;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=fullpower", "spring.data.redis.database=6"})
class Role03FullPowerBlackBoxTest extends Role03ContractSupport {
}
