package com.xmu.rbac3.infrastructure.aop;

import com.xmu.rbac3.infrastructure.aop.GrantMutationContext.MutationAuditPayload;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.SharedRbacPersistenceSupport;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 事务内（{@code @Order(20)}，严格运行在 {@code TransactionInterceptor(order=10)} 内部）的写用例统一收尾切面。
 *
 * <p>严格遵循审查红线 3：
 * <ol>
 *   <li>业务方法执行完毕但在数据库事务提交前：仅当 {@code checkLastAdmin = true} 时核验至少保留一名有效可操作后台的 {@code SUPER_ADMIN}；</li>
 *   <li>同一本地数据库事务内写入 {@code sys_audit_log} {@code SUCCESS} 记录（若审计落库失败，连同业务修改原子回滚！）；</li>
 *   <li>注册 {@code afterCommit} 钩子将审计视图投递至 MongoDB {@code rbac_audit_log_views}。</li>
 * </ol>
 */
@Aspect
@Component
@Order(20)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class GrantMutationAspect {

    private final SharedRbacPersistenceSupport persistenceSupport;

    public GrantMutationAspect(SharedRbacPersistenceSupport persistenceSupport) {
        this.persistenceSupport = persistenceSupport;
    }

    @Around("@annotation(grantMutation)")
    public Object coordinateInTransaction(ProceedingJoinPoint pjp, GrantMutation grantMutation) throws Throwable {
        try {
            Object result = pjp.proceed();
            if (grantMutation.checkLastAdmin()) {
                persistenceSupport.assertAtLeastOneOperableSuperAdminRemains();
            }
            MutationAuditPayload payload = GrantMutationContext.consume();
            persistenceSupport.writeLocalSuccessAuditInCurrentTx(
                    grantMutation.eventType(),
                    grantMutation.objectType(),
                    payload != null ? payload.objectId() : null,
                    payload != null ? payload.targetSummary() : pjp.getSignature().getName(),
                    payload != null ? payload.beforeSnapshot() : null,
                    payload != null ? payload.afterSnapshot() : null);
            return result;
        } finally {
            GrantMutationContext.clear();
        }
    }
}
