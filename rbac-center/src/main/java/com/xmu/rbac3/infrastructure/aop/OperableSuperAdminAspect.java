package com.xmu.rbac3.infrastructure.aop;

import com.xmu.rbac3.infrastructure.persistence.adapter.shared.RbacSnapshotPersistenceLoader;
import com.xmu.rbac3.service.port.log.PreserveOperableSuperAdmin;
import com.xmu.rbac3.service.shared.policy.OperableSuperAdminPolicy;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 专职守护最后一位根部门可操作超级管理员（{@code SUPER_ADMIN}）的事务内提交前底线切面。
 *
 * <p>切面顺序说明（{@code @Order(25)}）：
 * <ul>
 *   <li>外层 {@code TransactionInterceptor(order = 10)} 开启本地数据库事务；</li>
 *   <li>中层 {@link GrantMutationAspect}（{@code @Order(20)}）管理审计载荷生命周期；</li>
 *   <li>内层本切面（{@code @Order(25)}）在目标写业务修改落入当前事务缓冲后、写审计与事务提交前执行超管底线核验，
 *       一旦跌破底线立即抛出 {@code LAST_SUPER_ADMIN}，跳过无效审计写入并触发整笔事务回滚。</li>
 * </ul>
 */
@Aspect
@Component
@Order(25)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class OperableSuperAdminAspect {

    private final RbacSnapshotPersistenceLoader snapshotLoader;
    private final OperableSuperAdminPolicy operableSuperAdminPolicy;

    /**
     * 装配持久化快照加载器与纯领域超管可操作性裁决策略。
     *
     * <p>职责：连接数据快照抓取与纯内存业务底线策略，使切面自身不耦合底层 SQL 也不在持久化层写业务抛错。
     * <p>GRASP：纯虚构（Pure Fabrication）与间接（Indirection）。
     *
     * @param snapshotLoader           关系库状态快照加载器
     * @param operableSuperAdminPolicy 最后可操作超级管理员纯领域策略
     */
    public OperableSuperAdminAspect(
            RbacSnapshotPersistenceLoader snapshotLoader,
            OperableSuperAdminPolicy operableSuperAdminPolicy) {
        this.snapshotLoader = snapshotLoader;
        this.operableSuperAdminPolicy = operableSuperAdminPolicy;
    }

    /**
     * 在标注了 {@link PreserveOperableSuperAdmin} 的写方法完成后、当前数据库事务提交前核验超管可操作性底线。
     *
     * <p>职责：放行目标写方法执行，随后从当前事务内最新状态加载快照并交由 {@link OperableSuperAdminPolicy} 裁决。
     * <p>GRASP：高内聚（High Cohesion）。本切面只承担超管底线守护这一项职责，不混杂审计落库或缓存清理。
     *
     * @param pjp                        目标连接点
     * @param preserveOperableSuperAdmin 声明式超管保护契约注解
     * @return 目标业务方法原始返回值
     * @throws Throwable 目标业务异常或 {@code LAST_SUPER_ADMIN} 底线阻断异常
     */
    @Around("@annotation(preserveOperableSuperAdmin)")
    public Object verifyOperableSuperAdminBeforeCommit(
            ProceedingJoinPoint pjp,
            PreserveOperableSuperAdmin preserveOperableSuperAdmin) throws Throwable {
        Object result = pjp.proceed();
        operableSuperAdminPolicy.assertAtLeastOneOperableSuperAdminRemains(
                snapshotLoader.loadOperableSuperAdminSnapshot());
        return result;
    }
}
