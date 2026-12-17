package com.xmu.rbac3.service.shared.cache;

/**
 * 跨三套后端设计范式（{@code structured} / {@code ddd} / {@code fullpower}）与共享治理平面复用的缓存区名称常量目录。
 *
 * <p>位于 {@code service.shared.cache}，保持 100% 纯 JDK 零框架耦合，消除多处服务各自硬编码缓存区名称导致配置漂移的风险。
 */
public final class RbacCacheNames {

    /** 按永久主体标识 {@code subject} 解析有效用户基础档案的缓存区（{@code GET /auth/users/{userId}}）。 */
    public static final String USER_LOOKUP = "rbac:user-lookup";

    /** 启用态组织部门分页目录缓存区（{@code GET /auth/departments}）。 */
    public static final String DEPT_PAGE = "rbac:dept-page";

    /** 指定启用部门下活动用户分页缓存区（{@code GET /auth/departments/{deptId}/users}）。 */
    public static final String DEPT_USERS = "rbac:dept-users";

    /** 已登记业务系统元数据缓存区。 */
    public static final String SYSTEM_META = "rbac:system-meta";

    /**
     * 私有构造器，禁止实例化纯常量目录类。
     *
     * <p>职责：封闭常量持有类实例化入口。
     * <p>GRASP：保护变化（Protected Variations）。集中统一全仓 Spring Cache / Redis 命名空间契约。
     */
    private RbacCacheNames() {
    }
}
