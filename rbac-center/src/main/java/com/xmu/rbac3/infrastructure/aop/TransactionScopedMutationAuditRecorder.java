package com.xmu.rbac3.infrastructure.aop;

import com.xmu.rbac3.service.port.log.GrantMutation;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Component;

/**
 * {@link MutationAuditRecorder} 的同事务生命周期封装实现（消除审查项 H03）。
 *
 * <p>设计改进：
 * <ul>
 *   <li>业务服务只依赖显式注入的 {@link MutationAuditRecorder} 接口，不再调用基础设施静态 {@code ThreadLocal} 方法；</li>
 *   <li>在登记时强制校验 {@code objectId} 与 {@code targetSummary} 非空白，在切面消费时强制校验必要载荷已登记，
 *       杜绝因遗漏登记而静默生成缺少目标对象 ID 的半残废审计记录；</li>
 *   <li>线程内存储完全私有封装在 {@code infrastructure.aop} 包内，仅允许同包 {@link GrantMutationAspect} 消费与清理。</li>
 * </ul>
 */
@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class TransactionScopedMutationAuditRecorder implements MutationAuditRecorder {

    /**
     * 封装单笔写操作待落入 {@code sys_audit_log} 的必填审计载荷。
     */
    record MutationAuditPayload(
            String objectId,
            String targetSummary,
            Map<String, Object> beforeSnapshot,
            Map<String, Object> afterSnapshot
    ) {
    }

    private final ThreadLocal<MutationAuditPayload> currentPayload = new ThreadLocal<>();

    /**
     * 构造事务内审计载荷记录器。
     *
     * <p>职责：初始化受切面生命周期严格托管的审计交接缓冲区。
     * <p>GRASP：纯虚构（Pure Fabrication）与信息专家（Information Expert）。集中掌管单次写事务审计载荷的登记、必填项校验、消费与兜底清理。
     */
    public TransactionScopedMutationAuditRecorder() {
    }

    /**
     * 登记当前写用例的业务审计目标标识、中文摘要及前后脱敏快照。
     *
     * <p>职责：强制校验 {@code objectId} 与 {@code targetSummary} 非空白，防御性拷贝前后快照映射后存入当前事务槽位。
     * <p>GRASP：保护变化（Protected Variations）。向三套业务范式暴露统一的显式端口方法，隐藏底层线程槽位管理细节。
     *
     * @param objectId       被变更业务对象标识（不可为空白）
     * @param targetSummary  中文操作摘要（不可为空白）
     * @param beforeSnapshot 变更前关键字段摘要
     * @param afterSnapshot  变更后关键字段摘要
     */
    @Override
    public void recordMutation(
            String objectId,
            String targetSummary,
            Map<String, Object> beforeSnapshot,
            Map<String, Object> afterSnapshot) {
        if (objectId == null || objectId.isBlank()) {
            throw new IllegalArgumentException("Mutation audit objectId must not be blank");
        }
        if (targetSummary == null || targetSummary.isBlank()) {
            throw new IllegalArgumentException("Mutation audit targetSummary must not be blank");
        }
        currentPayload.set(new MutationAuditPayload(
                objectId.trim(),
                targetSummary.trim(),
                beforeSnapshot == null ? Map.of() : new LinkedHashMap<>(beforeSnapshot),
                afterSnapshot == null ? Map.of() : new LinkedHashMap<>(afterSnapshot)));
    }

    /**
     * 供同包 {@link GrantMutationAspect} 在写业务方法正常返回后取出并清空已登记的必填审计载荷。
     *
     * <p>职责：读取并移除当前事务登记的审计载荷；若标注了 {@link GrantMutation} 的方法未登记载荷，立即抛出异常防止落入残缺审计。
     *
     * @param methodSignature 目标方法签名（用于生成清晰的契约违例提示）
     * @return 非空的审计载荷
     */
    MutationAuditPayload consumeRequiredPayload(String methodSignature) {
        MutationAuditPayload payload = currentPayload.get();
        currentPayload.remove();
        if (payload == null) {
            throw new IllegalStateException(
                    "@GrantMutation method completed without calling MutationAuditRecorder#recordMutation: "
                            + methodSignature);
        }
        return payload;
    }

    /**
     * 供同包 {@link GrantMutationAspect} 在进入前与 {@code finally} 退栈时无条件清空当前线程槽位，防止任何残留。
     *
     * <p>职责：确保异常回滚或嵌套调用退出后线程状态绝对干净。
     */
    void clear() {
        currentPayload.remove();
    }
}
