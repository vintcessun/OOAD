package com.xmu.rbac3.infrastructure.crypto;

import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * 口令 BCrypt 单向哈希与 72 UTF-8 字节防静默截断适配器（成绩办法 V8 第 2 条）。
 */
@Component
public class BcryptPasswordCryptoAdapter implements PasswordCryptoPort {

    private static final int MIN_CHARS = 8;
    private static final int MAX_CHARS = 64;
    private static final int MAX_UTF8_BYTES = 72;

    private final BCryptPasswordEncoder encoder;

    /**
     * 责任：按配置成本因子初始化标准 {@link BCryptPasswordEncoder}。
     *
     * <p>GRASP：保护变化（Protected Variations）。封装 BCrypt 强度参数，业务层仅通过稳定端口处理口令。
     */
    public BcryptPasswordCryptoAdapter(@Value("${app.crypto.bcrypt-strength:10}") int strength) {
        this.encoder = new BCryptPasswordEncoder(strength);
    }

    /**
     * 责任：校验新口令字符范围（8..64）与 UTF-8 字节上限（<= 72）后生成 BCrypt 摘要。
     *
     * <p>GRASP：信息专家（Information Expert）。本适配器掌握 BCrypt 底层 72 字节截断特性，在编码入口前置阻断超长多字节口令。
     */
    @Override
    public String hashNewPassword(String rawPassword) {
        if (rawPassword == null || rawPassword.isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "密码不能为空");
        }
        int charLen = rawPassword.length();
        if (charLen < MIN_CHARS || charLen > MAX_CHARS) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "密码长度须为 8～64 个字符");
        }
        int byteLen = rawPassword.getBytes(StandardCharsets.UTF_8).length;
        if (byteLen > MAX_UTF8_BYTES) {
            throw new BusinessException(
                    BusinessErrorCode.INVALID_ARGUMENT,
                    "密码 UTF-8 字节长度不能超过 72 字节（防止 BCrypt 静默截断）");
        }
        return encoder.encode(rawPassword);
    }

    /**
     * 责任：在登录入口校验口令是否与存储的 BCrypt 哈希匹配；超 72 UTF-8 字节直接判定不匹配。
     *
     * <p>GRASP：信息专家（Information Expert）。杜绝攻击者用前 72 字节相同的超长密码命中同一 BCrypt 摘要。
     */
    @Override
    public boolean matchesLoginPassword(String rawPassword, String bcryptHash) {
        if (rawPassword == null || bcryptHash == null || bcryptHash.isBlank()) {
            return false;
        }
        if (rawPassword.getBytes(StandardCharsets.UTF_8).length > MAX_UTF8_BYTES) {
            return false;
        }
        return encoder.matches(rawPassword, bcryptHash);
    }
}
