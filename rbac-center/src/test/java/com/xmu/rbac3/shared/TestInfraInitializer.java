package com.xmu.rbac3.shared;

import com.github.fppt.jedismock.RedisServer;
import de.bwaldvogel.mongo.MongoServer;
import de.bwaldvogel.mongo.backend.memory.MemoryBackend;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.Set;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * 启动真实 TCP 线协议的嵌入式 MongoDB Server（{@code mongo-java-server}）与真实 RESP 协议 Redis Server（{@code jedis-mock}），
 * 确保测试全程使用真实的 {@code MongoTemplate}/{@code ReactiveMongoTemplate} 与 {@code RedisCacheManager}/{@code StringRedisTemplate}/{@code ReactiveStringRedisTemplate}！
 */
public class TestInfraInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    private static volatile MongoServer mongoServer;
    private static volatile String mongoUri;
    private static volatile RedisServer redisServer;
    private static volatile int redisPort;

    private static synchronized void ensureStarted() {
        if (mongoServer == null) {
            MongoServer server = new MongoServer(new MemoryBackend());
            InetSocketAddress addr = server.bind();
            mongoServer = server;
            mongoUri = "mongodb://127.0.0.1:" + addr.getPort() + "/rbac_logs_test";
            Runtime.getRuntime().addShutdownHook(new Thread(server::shutdownNow));
        }
        if (redisServer == null) {
            try {
                RedisServer server = RedisServer.newRedisServer();
                server.start();
                redisServer = server;
                redisPort = server.getBindPort();
                Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                    try {
                        server.stop();
                    } catch (IOException ignored) {
                    }
                }));
            } catch (IOException ex) {
                throw new IllegalStateException("Failed to start embedded TCP RedisServer", ex);
            }
        }
    }

    public static String mongoUri() {
        ensureStarted();
        return mongoUri;
    }

    public static int redisPort() {
        ensureStarted();
        return redisPort;
    }

    @Override
    public void initialize(ConfigurableApplicationContext applicationContext) {
        ensureStarted();
        TestPropertyValues.of(
                "spring.data.mongodb.uri=" + mongoUri,
                "spring.data.redis.host=127.0.0.1",
                "spring.data.redis.port=" + redisPort
        ).applyTo(applicationContext.getEnvironment());
    }
}
