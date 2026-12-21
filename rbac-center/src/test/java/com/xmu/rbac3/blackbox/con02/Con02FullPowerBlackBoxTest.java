package com.xmu.rbac3.blackbox.con02;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"app.backend-strategy=fullpower", "spring.data.redis.database=6"})
class Con02FullPowerBlackBoxTest extends Con02ContractSupport {
}
