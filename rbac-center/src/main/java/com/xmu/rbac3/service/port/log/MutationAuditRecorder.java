package com.xmu.rbac3.service.port.log;

import java.util.Map;

/**
 * 写用例事务内的显式业务审计登记端口。
 *
 * <p>设计目的：替代业务层直接调用基础设施静态 {@code ThreadLocal} 的隐式共享协议，
 * 让三套范式的应用服务通过明确协作契约交接审计目标标识、中文操作摘要与脱敏前后状态快照。
 */
public interface MutationAuditRecorder {

    /**
     * 在当前写事务中登记一条待同事务落入 {@code sys_audit_log} 的业务变更审计载荷。
     *
     * <p>职责：接收非空的目标业务对象标识、人类可读的目标摘要及脱敏前后值映射，供事务内审计切面在同一本地事务提交前持久化。
     * <p>GRASP：纯虚构（Pure Fabrication）与低耦合（Low Coupling）。审计数据交接不属于任何单一业务领域实体，
     * 通过窄接口显式声明依赖，解除业务服务对底层 AOP 上下文容器实现细节的耦合。
     *
     * @param objectId       被变更业务对象的稳定标识（不可为空白）
     * @param targetSummary  面向管理员审阅的中文操作摘要（不可为空白）
     * @param beforeSnapshot 变更前关键业务字段快照（允许为空映射，绝不含明文口令或令牌）
     * @param afterSnapshot  变更后关键业务字段快照（允许为空映射，绝不含明文口令或令牌）
     */
    void recordMutation(
            String objectId,
            String targetSummary,
            Map<String, Object> beforeSnapshot,
            Map<String, Object> afterSnapshot);
}
