package com.xmu.rbac3.e2e;

import com.xmu.rbac3.Rbac3CenterApplication;
import com.xmu.rbac3.shared.TestInfraInitializer;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.concurrent.CountDownLatch;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * 前端 Playwright 真实全链路 E2E 联调双平面后端启动器（测试期专用入口，不污染生产依赖）。
 *
 * <p>在同一 JVM 内启动嵌入式真实 TCP MongoDB、真实 RESP Redis、共享内存 H2（MySQL 兼容模式）以及共享 RS256 密钥对，
 * 先引导 Servlet MVC 写与全量管理平面完成建表和 {@code Rbac3BootstrapDataInitializer} 权威加密验签基线自举，
 * 在 {@code fullpower} 策略下继续引导 Spring WebFlux + R2DBC 高频只读平面，供 Vite 代理按真实生产分流规则联调。
 */
public final class Rbac3E2eDualPlaneLauncher {

    private static final String SHARED_H2_NAME = "rbac3_e2e_shared";
    private static final String JDBC_URL =
            "jdbc:h2:mem:" + SHARED_H2_NAME + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
    private static final String R2DBC_URL =
            "r2dbc:h2:mem:///" + SHARED_H2_NAME + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";

    private Rbac3E2eDualPlaneLauncher() {
    }

    /**
     * 启动真实 MVC（及 {@code fullpower} 下的 WebFlux 响应式）后端服务并阻塞保持运行直至进程收到终止信号。
     *
     * @param args 命令行参数（端口与策略也可由环境变量覆盖）
     * @throws Exception 密钥生成或容器启动失败时抛出
     */
    public static void main(String[] args) throws Exception {
        String strategy = envOrDefault("APP_BACKEND_STRATEGY", "fullpower");
        int mvcPort = Integer.parseInt(envOrDefault("RBAC_E2E_MVC_PORT", "18081"));
        int reactivePort = Integer.parseInt(envOrDefault("RBAC_E2E_REACTIVE_PORT", "18082"));

        String mongoUri = TestInfraInitializer.mongoUri();
        int redisPort = TestInfraInitializer.redisPort();

        KeyPairGenerator keyGen = KeyPairGenerator.getInstance("RSA");
        keyGen.initialize(2048);
        KeyPair keyPair = keyGen.generateKeyPair();
        String privateKeyPem = toPem("PRIVATE KEY", keyPair.getPrivate().getEncoded());
        String publicKeyPem = toPem("PUBLIC KEY", keyPair.getPublic().getEncoded());

        ConfigurableApplicationContext mvcContext = new SpringApplicationBuilder(Rbac3CenterApplication.class)
                .web(WebApplicationType.SERVLET)
                .run(
                        "--server.address=127.0.0.1",
                        "--server.port=" + mvcPort,
                        "--spring.jmx.enabled=false",
                        "--app.backend-strategy=" + strategy,
                        "--app.bootstrap.enabled=true",
                        "--spring.datasource.url=" + JDBC_URL,
                        "--spring.data.mongodb.uri=" + mongoUri,
                        "--spring.data.redis.host=127.0.0.1",
                        "--spring.data.redis.port=" + redisPort,
                        "--app.jwt.allow-ephemeral-key=false",
                        "--app.jwt.private-key-pem=" + privateKeyPem,
                        "--app.jwt.public-key-pem=" + publicKeyPem);

        ConfigurableApplicationContext reactiveContext = null;
        if ("fullpower".equalsIgnoreCase(strategy)) {
            reactiveContext = new SpringApplicationBuilder(Rbac3CenterApplication.class)
                    .web(WebApplicationType.REACTIVE)
                    .profiles("reactive")
                    .run(
                            "--server.address=127.0.0.1",
                            "--server.port=" + reactivePort,
                            "--spring.jmx.enabled=false",
                            "--app.backend-strategy=fullpower",
                            "--app.bootstrap.enabled=false",
                            "--spring.r2dbc.url=" + R2DBC_URL,
                            "--spring.data.mongodb.uri=" + mongoUri,
                            "--spring.data.redis.host=127.0.0.1",
                            "--spring.data.redis.port=" + reactivePortOrRedis(redisPort),
                            "--app.jwt.allow-ephemeral-key=false",
                            "--app.jwt.private-key-pem=" + privateKeyPem,
                            "--app.jwt.public-key-pem=" + publicKeyPem);
        }

        ConfigurableApplicationContext reactiveRef = reactiveContext;
        CountDownLatch stopLatch = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            stopLatch.countDown();
            if (reactiveRef != null) {
                try {
                    reactiveRef.close();
                } catch (Exception ignored) {
                }
            }
            try {
                mvcContext.close();
            } catch (Exception ignored) {
            }
        }));

        System.out.printf(
                "[RBAC3-E2E-READY] strategy=%s mvc=http://127.0.0.1:%d reactive=%s%n",
                strategy,
                mvcPort,
                reactiveRef != null ? "http://127.0.0.1:" + reactivePort : "disabled");
        System.out.flush();
        stopLatch.await();
    }

    private static int reactivePortOrRedis(int redisPort) {
        return redisPort;
    }

    private static String envOrDefault(String key, String fallback) {
        String value = System.getenv(key);
        return (value == null || value.isBlank()) ? fallback : value.trim();
    }

    private static String toPem(String type, byte[] derBytes) {
        String base64 = Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(derBytes);
        return "-----BEGIN " + type + "-----\n" + base64 + "\n-----END " + type + "-----";
    }
}
