package com.xmu.rbac3.service.shared.policy;

import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import java.nio.charset.StandardCharsets;

/**
 * 统一口令字节上界与本人改密复杂度纯领域校验策略（零 Spring 框架依赖）。
 *
 * <p>职责：
 * <ul>
 *   <li>登录入口（{@code ID-02}）：前置拦截超过 72 UTF-8 字节的口令输入并统一返回 {@code 400 INVALID_ARGUMENT}，
 *       避免落入 BCrypt 尾部静默截断或误记入密码错误锁定计数；</li>
 *   <li>本人改密（{@code ID-03}）：统一核验新密码满足 8～64 个字符、UTF-8 编码不超过 72 字节、与原密码不同，
 *       且同时包含大写字母、小写字母、数字与特殊字符四类字符（与前端 {@code meetsPolicy} 规则完全对齐）。</li>
 * </ul>
 */
public final class PasswordComplexityPolicy {

    private static final int MIN_CHARS = 8;
    private static final int MAX_CHARS = 64;
    private static final int MAX_UTF8_BYTES = 72;

    /**
     * 私有构造器，禁止实例化纯静态口令规则工具类。
     *
     * <p>职责：收拢跨三范式复用的无状态口令输入边界与复杂度校验逻辑。
     * <p>GRASP：纯虚构（Pure Fabrication）。将与持久化及框架无关的密码策略集中管理，防止三套实现出现规则漂移。
     */
    private PasswordComplexityPolicy() {
    }

    /**
     * 校验登录提交的明文口令 UTF-8 字节数不超过 BCrypt 72 字节上限（{@code ID-02}）。
     *
     * <p>职责：在查询用户与执行 BCrypt 比对前按参数非法快速拒绝超 72 UTF-8 字节的口令。
     * <p>GRASP：信息专家（Information Expert）。依据口令字节序列自身特征执行零 I/O 前置校验。
     *
     * @param rawPassword 登录提交的明文密码
     */
    public static void assertLoginPasswordWithinBcryptByteLimit(String rawPassword) {
        if (rawPassword == null || rawPassword.isEmpty()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "用户名与密码不能为空");
        }
        int utf8Bytes = rawPassword.getBytes(StandardCharsets.UTF_8).length;
        if (utf8Bytes > MAX_UTF8_BYTES) {
            throw new BusinessException(
                    BusinessErrorCode.INVALID_ARGUMENT,
                    "登录口令 UTF-8 字节长度（" + utf8Bytes + "）不得超过 72 字节上限");
        }
    }

    /**
     * 校验本人修改密码时的新旧口令完整性、新旧差异、字符与 UTF-8 字节长度及四类字符复杂度（{@code ID-03}）。
     *
     * <p>职责：在校验原密码哈希或推进 {@code tokenVersion} 之前，拒绝空值、超界、复用原密码或缺少大写/小写/数字/特殊字符的新密码。
     * <p>GRASP：信息专家（Information Expert）与高内聚（High Cohesion）。将 {@code ID-03} 本人改密的全部输入不变量内聚在单一策略入口。
     *
     * @param oldRawPassword 原口令明文
     * @param newRawPassword 新口令明文
     */
    public static void assertSelfChangePasswordPolicy(String oldRawPassword, String newRawPassword) {
        if (oldRawPassword == null || oldRawPassword.isEmpty()
                || newRawPassword == null || newRawPassword.isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "原密码与新密码不能为空");
        }
        int charLen = newRawPassword.length();
        if (charLen < MIN_CHARS || charLen > MAX_CHARS) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "新密码长度须在 8–64 字符之间");
        }
        int utf8Bytes = newRawPassword.getBytes(StandardCharsets.UTF_8).length;
        if (utf8Bytes > MAX_UTF8_BYTES) {
            throw new BusinessException(
                    BusinessErrorCode.INVALID_ARGUMENT,
                    "新密码 UTF-8 字节长度（" + utf8Bytes + "）不得超过 BCrypt 72 字节上限");
        }
        if (oldRawPassword.equals(newRawPassword)) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "新密码不能与原密码相同");
        }
        if (!containsRequiredCharacterClasses(newRawPassword)) {
            throw new BusinessException(
                    BusinessErrorCode.INVALID_ARGUMENT,
                    "新密码必须同时包含大写字母、小写字母、数字和特殊字符");
        }
    }

    /**
     * 判断候选口令是否同时包含大写英文字母、小写英文字母、数字与非字母数字特殊字符。
     *
     * <p>职责：逐字符扫描判定四类字符覆盖情况，与前端 {@code password.ts#meetsPolicy} 严格一致。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param password 非空候选口令
     * @return 四类字符均存在时返回 {@code true}
     */
    public static boolean containsRequiredCharacterClasses(String password) {
        boolean hasUpper = false;
        boolean hasLower = false;
        boolean hasDigit = false;
        boolean hasSpecial = false;
        for (int i = 0; i < password.length(); i++) {
            char ch = password.charAt(i);
            if (ch >= 'A' && ch <= 'Z') {
                hasUpper = true;
            } else if (ch >= 'a' && ch <= 'z') {
                hasLower = true;
            } else if (ch >= '0' && ch <= '9') {
                hasDigit = true;
            } else {
                hasSpecial = true;
            }
        }
        return hasUpper && hasLower && hasDigit && hasSpecial;
    }
}
