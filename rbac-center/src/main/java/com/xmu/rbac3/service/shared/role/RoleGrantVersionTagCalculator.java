package com.xmu.rbac3.service.shared.role;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * 角色在单个业务系统下直接 UI 授权集合的乐观并发强版本标签（Strong Version Tag / ETag）计算器。
 *
 * <p>设计分离说明：将乐观并发指纹编码从图论与权限树推导算法 {@link RbacDerivationAlgorithms} 中解耦，保证图论算法类的单一高内聚。
 */
public final class RoleGrantVersionTagCalculator {

    /**
     * 私有构造器，禁止实例化静态并发指纹计算工具类。
     */
    private RoleGrantVersionTagCalculator() {
    }

    /**
     * 按目标角色在目标业务系统已排序的直接授权 UI ID 集合计算确定性强版本指纹（用于 {@code If-Match} 412 并发防覆盖校验）。
     *
     * <p>GRASP：纯虚构（Pure Fabrication）。仅依赖系统编码、角色标识与直接授权 ID 集合产出可复现的内容摘要标签。
     *
     * @param systemCode  目标业务系统编码
     * @param roleId      目标角色主键 ID
     * @param directUiIds 当前直接授予的 UI 资源 ID 集合
     * @return 带双引号的确定性强版本标签（如 {@code "g-3a9f..."}）
     */
    public static String computeStrongVersionTag(String systemCode, long roleId, Collection<Long> directUiIds) {
        String sorted = new TreeSet<>(directUiIds).stream()
                .map(String::valueOf)
                .collect(Collectors.joining(","));
        String raw = "rbac3-grant|" + systemCode + "|" + roleId + "|" + sorted;
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder("\"g-");
            for (int i = 0; i < 12; i++) {
                sb.append(String.format("%02x", hash[i]));
            }
            sb.append("\"");
            return sb.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
