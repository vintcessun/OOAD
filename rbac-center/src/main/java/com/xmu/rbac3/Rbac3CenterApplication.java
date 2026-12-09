package com.xmu.rbac3;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * RBAC3 统一身份与权限中心单一工程启动入口。
 *
 * <p>支持两种运行平面与三套业务设计范式：
 * <ul>
 *   <li>Servlet MVC 平面（默认）：通过 {@code app.backend-strategy} 条件装配 {@code structured}、{@code ddd} 或 {@code fullpower}；</li>
 *   <li>Reactive WebFlux 平面（{@code reactive} profile，仅 {@code fullpower}）：通过 {@code RouterFunction} + {@code Spring Data R2DBC} +
 *       {@code ReactiveStringRedisTemplate} + {@code ReactiveMongoTemplate} 承载高频只读身份与鉴权 API。</li>
 * </ul>
 */
@SpringBootApplication
public class Rbac3CenterApplication {

    /**
     * 责任：启动 Spring Boot 应用容器。
     *
     * <p>本方法未单独引入 GRASP 业务职责分配，仅作为 JVM 进程入口委托 {@link SpringApplication} 完成容器引导。
     */
    public static void main(String[] args) {
        SpringApplication.run(Rbac3CenterApplication.class, args);
    }
}
