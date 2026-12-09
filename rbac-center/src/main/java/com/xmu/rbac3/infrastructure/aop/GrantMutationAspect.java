package com.xmu.rbac3.infrastructure.aop;

import com.xmu.rbac3.infrastructure.aop.TransactionScopedMutationAuditRecorder.MutationAuditPayload;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.TransactionalAuditPersistenceSupport;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 事务内（{@code @Order(20)}，严格运行在 {@code TransactionInterceptor(order = 10)} 内部）的业务写操作本地审计切面。
 *
 * <p>设计整改说明（落实审查红线 3 及审查项 C04、H01、H03）：
 * <ol>
 *   <li>切面职责严格收敛为“同事务写 {@code sys_audit_log} {@code SUCCESS} 审计并注册提交后 MongoDB 视图投影”，不再通过布尔开关混入超管检查；</li>
 *   <li>通过受生命周期托管的 {@link TransactionScopedMutationAuditRecorder} 读取显式登记的必填审计载荷，杜绝残缺 {@code null} 目标 ID 审计；</li>
 *   <li>写审计不再附带无条件清空系统元数据缓存的副作用。</li>
 * </ol>
 */
@Aspect
@Component
@Order(20)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class GrantMutationAspect {

    private final TransactionalAuditPersistenceSupport auditPersistenceSupport;
    private final TransactionScopedMutationAuditRecorder auditRecorder;

    /**
     * 装配专职同事务审计持久化组件与事务级审计载荷记录器。
     *
     * <p>职责：注入审计落库支持与受控审计载荷容器。
     * <p>GRASP：纯虚构（Pure Fabrication）与高内聚（High Cohesion）。专注于声明式同事务审计闭环，不耦合任何业务仓储或缓存清理。
     *
     * @param auditPersistenceSupport 同事务关系库审计落盘与 MongoDB 投影组件
     * @param auditRecorder           显式审计登记端口的同包生命周期实现
     */
    public GrantMutationAspect(
            TransactionalAuditPersistenceSupport auditPersistenceSupport,
            TransactionScopedMutationAuditRecorder auditRecorder) {
        this.auditPersistenceSupport = auditPersistenceSupport;
        this.auditRecorder = auditRecorder;
    }

    /**
     * 环绕标注了 {@link GrantMutation} 的写用例方法，在业务执行与超管底线校验全部通过后、事务提交前写入本地成功审计。
     *
     * <p>职责：入口先清理潜在残留槽位，目标方法成功返回后消费必填审计载荷并调用 {@link TransactionalAuditPersistenceSupport} 同事务落库，
     * 退出时在 {@code finally} 中确保线程槽位归零。
     * <p>GRASP：间接（Indirection）。统一承接写事务收尾审计，消除二十余个业务方法末尾手工重复写审计代码的坏味道。
     *
     * @param pjp           目标连接点
     * @param grantMutation 声明式审计事件元数据注解
     * @return 目标写方法原始返回值
     * @throws Throwable 目标业务异常或审计持久化失败异常（均触发外层事务原子回滚）
     */
    @Around("@annotation(grantMutation)")
    public Object recordAuditInCurrentTransaction(ProceedingJoinPoint pjp, GrantMutation grantMutation) throws Throwable {
        auditRecorder.clear();
        try {
            Object result = pjp.proceed();
            MutationAuditPayload payload = auditRecorder.consumeRequiredPayload(pjp.getSignature().toShortString());
            auditPersistenceSupport.writeLocalSuccessAuditInCurrentTx(
                    grantMutation.eventType(),
                    grantMutation.objectType(),
                    payload.objectId(),
                    payload.targetSummary(),
                    payload.beforeSnapshot(),
                    payload.afterSnapshot());
            return result;
        } finally {
            auditRecorder.clear();
        }
    }
}
