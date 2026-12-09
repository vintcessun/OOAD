package com.xmu.rbac3.config;

import java.util.Set;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 启动期后端设计范式配置合法性校验器。
 *
 * <p>严格遵循 {@code shared-controller-backends} 装配门禁：显式空值、拼写错误或未知的 {@code app.backend-strategy}
 * 必须在容器启动阶段立即失败，禁止静默回退到其他实现；Reactive 平面仅允许在 {@code fullpower} 满血模型下启动。
 */
@Component
public class BackendStrategyValidator implements InitializingBean {

    private static final Set<String> ALLOWED_STRATEGIES = Set.of("structured", "ddd", "fullpower");

    private final Environment environment;

    /**
     * 责任：注入运行环境配置源以便在启动期核验策略合法性。
     *
     * <p>GRASP：保护变化（Protected Variations）。将策略名合法性与运行平面约束集中在装配层启动钩子校验，
     * 避免错误配置延迟到首个 HTTP 请求才暴露。
     */
    public BackendStrategyValidator(Environment environment) {
        this.environment = environment;
    }

    /**
     * 责任：核验 {@code app.backend-strategy} 与 {@code spring.main.web-application-type} 的组合合法性。
     *
     * <p>GRASP：信息专家（Information Expert）。本组件直接持有 {@link Environment}，掌握当前激活的策略值与 Web 容器类型，
     * 能准确拦截空白/未知策略及“非满血模型误开 WebFlux 平面”的违规组合（成绩办法 V8 第 6 条）。
     */
    @Override
    public void afterPropertiesSet() {
        String raw = environment.getProperty("app.backend-strategy");
        if (raw == null || raw.isBlank() || !ALLOWED_STRATEGIES.contains(raw.trim())) {
            throw new IllegalStateException(
                    "Invalid app.backend-strategy='" + raw + "'. Allowed values: " + ALLOWED_STRATEGIES);
        }
        String webType = environment.getProperty("spring.main.web-application-type", "servlet");
        if ("reactive".equalsIgnoreCase(webType) && !"fullpower".equals(raw.trim())) {
            throw new IllegalStateException(
                    "Reactive WebFlux + R2DBC runtime is strictly restricted to app.backend-strategy=fullpower, got: " + raw);
        }
    }
}
