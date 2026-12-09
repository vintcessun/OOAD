package com.xmu.rbac3.service.fullpower.reactive;

import com.xmu.rbac3.service.fullpower.domain.FullPowerUserSession;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.ApiPermissionCheckResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.ApiPermissionListResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.CurrentIdentityResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.SessionActiveRolesResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.UiPermissionCheckResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentDirectoryQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.LookupUserResult;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.reactive.ReactiveHighFrequencyQueryUseCase;
import com.xmu.rbac3.service.port.security.OperatorContext;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * {@code fullpower} 专属响应式高频查询服务（全程非阻塞 {@link Mono} 流水线，复用满血 {@link FullPowerUserSession} 的纯快照读领域行为）。
 *
 * <p>设计整改说明（消除审查项 #2 与 H02）：
 * 按消费者隔离满血账号与会话的窄端口后，{@link FullPowerUserSession} 的高频只读判定方法直接基于自身已验签快照完成信息专家计算，
 * 本服务仅依赖真实所需的 {@link FullPowerReactiveReadPort}，彻底消除了原 {@code ReadOnlyReactivePersistenceGuard} 全部方法抛
 * {@code UnsupportedOperationException} 的里氏替换违例。
 */
@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.REACTIVE)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "fullpower")
public class FullPowerReactiveQueryService implements ReactiveHighFrequencyQueryUseCase {

    private final FullPowerReactiveReadPort reactiveReadPort;

    /**
     * 装配响应式 R2DBC + Reactive Redis 窄只读网关。
     *
     * <p>职责：仅注入响应式读平面真实调用的只读协作接口，零阻塞写端口、零占位异常假桩。
     * <p>GRASP：低耦合（Low Coupling）与保护变化（Protected Variations）。保持非阻塞查询链干净遵守 LSP 与接口隔离原则。
     *
     * @param reactiveReadPort 响应式窄只读协作端口
     */
    public FullPowerReactiveQueryService(FullPowerReactiveReadPort reactiveReadPort) {
        this.reactiveReadPort = reactiveReadPort;
    }

    /**
     * 响应式读取当前满血会话对象并调用 {@link FullPowerUserSession#toCurrentIdentity()} 产出 {@code GET /auth/me} 合并权限视图。
     *
     * <p>职责：构建非阻塞单元素 {@link Mono} 流，缺失认证上下文时经 {@code switchIfEmpty} 发出 401。
     * <p>GRASP：信息专家（Information Expert）。与 MVC 平面共用同一满血会话领域方法计算权限并集。
     *
     * @return 当前身份与有效权限并集单元素流
     */
    @Override
    public Mono<CurrentIdentityResult> getCurrentIdentityReactive() {
        return loadCurrentSessionReactive()
                .map(FullPowerUserSession::toCurrentIdentity);
    }

    /**
     * 响应式返回当前满血会话在受众业务系统获准调用的全部后端 API {@code operationId}。
     *
     * @return 当前有效 API 操作列表单元素流
     */
    @Override
    public Mono<ApiPermissionListResult> listCurrentApiPermissionsReactive() {
        return loadCurrentSessionReactive()
                .map(FullPowerUserSession::toApiPermissionList);
    }

    /**
     * 响应式判定当前满血会话能否调用指定后端 API {@code operationId}，并原样回显该标识。
     *
     * @param operationId 待校验的后端 API 操作唯一标识
     * @return API 权限判定结果单元素流
     */
    @Override
    public Mono<ApiPermissionCheckResult> checkCurrentApiPermissionReactive(String operationId) {
        if (operationId == null || operationId.isBlank()) {
            return Mono.error(new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "operationId 不能为空"));
        }
        return loadCurrentSessionReactive()
                .map(session -> session.evaluateApiPermission(operationId));
    }

    /**
     * 响应式判定当前满血会话是否拥有受众业务系统指定的有效 UI 权限短码。
     *
     * @param permissionCode 待核验的 UI 权限短码
     * @return UI 权限判定结果单元素流
     */
    @Override
    public Mono<UiPermissionCheckResult> checkCurrentUiPermissionReactive(String permissionCode) {
        if (permissionCode == null || permissionCode.isBlank()) {
            return Mono.error(new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "permission 不能为空"));
        }
        return loadCurrentSessionReactive()
                .map(session -> session.evaluateUiPermission(permissionCode));
    }

    /**
     * 响应式读取当前满血会话的可激活直接角色、已激活角色与动态约束状态（{@code SES-01}）。
     *
     * @return 会话激活角色与动态约束状态单元素流
     */
    @Override
    public Mono<SessionActiveRolesResult> getSessionActiveRolesReactive() {
        return loadCurrentSessionReactive()
                .flatMap(reactiveReadPort::buildSessionActiveRolesViewReactive);
    }

    /**
     * 响应式分页查询启用态组织部门目录（R2DBC + Reactive Redis 读缓存）。
     *
     * @param query 部门目录分页与过滤参数
     * @return 启用部门分页结果单元素流
     */
    @Override
    public Mono<DepartmentPageResult> listEnabledDepartmentsReactive(DepartmentDirectoryQuery query) {
        if (query.page() < 1 || query.pageSize() < 1 || query.pageSize() > 100) {
            return Mono.error(new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "分页参数越界"));
        }
        return reactiveReadPort.queryEnabledDepartmentsReactive(query);
    }

    /**
     * 响应式分页检索指定启用部门下的活动用户（R2DBC + 行级 HMAC 验签 + AES-256-GCM 解密 + Reactive Redis 缓存）。
     *
     * @param query 部门用户分页与关键字过滤参数
     * @return 部门活动用户分页结果单元素流
     */
    @Override
    public Mono<DepartmentUserPageResult> listEnabledDepartmentUsersReactive(DepartmentUserQuery query) {
        if (query.page() < 1 || query.pageSize() < 1 || query.pageSize() > 100) {
            return Mono.error(new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "分页参数越界"));
        }
        return reactiveReadPort.queryEnabledDepartmentUsersReactive(query);
    }

    /**
     * 响应式按永久不可变 {@code subject} 解析有效用户基础档案（R2DBC + 行级 HMAC 验签 + AES-256-GCM 解密 + Reactive Redis 缓存）。
     *
     * @param subject 用户永久不可变主体标识
     * @return 用户工号与姓名解析结果单元素流
     */
    @Override
    public Mono<LookupUserResult> lookupUserBySubjectReactive(String subject) {
        if (subject == null || subject.isBlank()) {
            return Mono.error(new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "userId(subject) 不能为空"));
        }
        return reactiveReadPort.lookupActiveUserBySubjectReactive(subject.trim());
    }

    /**
     * 从当前响应式安全上下文提取操作者，并经只读网关恢复满血会话对象。
     *
     * @return 当前满血会话对象单元素流
     */
    private Mono<FullPowerUserSession> loadCurrentSessionReactive() {
        return requireCurrentReactiveOperator()
                .flatMap(actor -> reactiveReadPort.loadFullPowerSessionReactive(
                        actor.sessionId(), actor.audienceSystemCode()));
    }

    /**
     * 从 {@link ReactiveSecurityContextHolder} 非阻塞提取当前已认证操作者上下文，未登录时发出 {@code 401 UNAUTHENTICATED}。
     *
     * @return 当前操作者上下文单元素流
     */
    private static Mono<OperatorContext> requireCurrentReactiveOperator() {
        return ReactiveSecurityContextHolder.getContext()
                .map(SecurityContext::getAuthentication)
                .filter(auth -> auth != null && auth.getPrincipal() instanceof OperatorContext)
                .map(Authentication::getPrincipal)
                .cast(OperatorContext.class)
                .switchIfEmpty(Mono.error(new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "未登录或访问令牌缺失")));
    }
}
