package com.xmu.rbac3.service.fullpower.reactive;

import com.xmu.rbac3.service.fullpower.application.FullPowerIdentitySessionService;
import com.xmu.rbac3.service.fullpower.domain.FullPowerUserSession;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.ApiPermissionCheckResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.ApiPermissionListResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.CurrentIdentityResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.SessionActiveRolesResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.UiPermissionCheckResult;
import com.xmu.rbac3.service.port.authz.AuthorizationSimulationUseCase.AuthorizationEvaluationResult;
import com.xmu.rbac3.service.port.authz.AuthorizationSimulationUseCase.AuthorizationSimulationCommand;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentDirectoryQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.LookupUserResult;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.reactive.ReactiveHighFrequencyQueryUseCase;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.shared.policy.AuthorizationSimulationPolicy;
import com.xmu.rbac3.service.shared.policy.AuthorizationSimulationPolicy.SimulationTargetQuery;
import java.util.Objects;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import reactor.core.publisher.Mono;

/**
 * {@code fullpower} 专属响应式高频查询服务（全程非阻塞 {@link Mono} 流水线，零基础设施依赖，复用满血 {@link FullPowerUserSession} 的纯领域行为）。
 */
public class FullPowerReactiveQueryService implements ReactiveHighFrequencyQueryUseCase {

    private final FullPowerReactiveReadPort reactiveReadPort;
    private final FullPowerReactiveSessionPort reactiveSessionPort;
    private final AuthorizationSimulationPolicy simulationPolicy;

    /**
     * 装配响应式 R2DBC 只读数据端口、满血会话恢复端口与纯领域模拟鉴权策略。
     *
     * <p>职责：仅注入响应式读平面真实调用的只读协作契约与无状态领域策略，零阻塞写端口、零基础设施实现反向依赖。
     * <p>GRASP：低耦合（Low Coupling）与保护变化（Protected Variations）。
     *
     * @param reactiveReadPort    响应式 R2DBC 窄只读数据端口
     * @param reactiveSessionPort 响应式满血会话加载与策略推导端口
     * @param simulationPolicy    纯内存无状态鉴权模拟推导策略
     */
    public FullPowerReactiveQueryService(
            FullPowerReactiveReadPort reactiveReadPort,
            FullPowerReactiveSessionPort reactiveSessionPort,
            AuthorizationSimulationPolicy simulationPolicy) {
        this.reactiveReadPort = reactiveReadPort;
        this.reactiveSessionPort = reactiveSessionPort;
        this.simulationPolicy = Objects.requireNonNull(simulationPolicy, "simulationPolicy must not be null");
    }

    /**
     * 响应式读取当前满血会话对象并调用 {@link FullPowerUserSession#mergedEffectivePermissions()} 产出 {@code GET /auth/me} 合并权限视图。
     *
     * <p>职责：构建非阻塞单元素 {@link Mono} 流，在应用边界将纯领域会话映射为公共结果。
     * <p>GRASP：信息专家（Information Expert）。与 MVC 平面共用同一满血会话领域方法计算权限并集。
     *
     * @return 当前身份与有效权限并集单元素流
     */
    @Override
    public Mono<CurrentIdentityResult> getCurrentIdentityReactive() {
        return loadCurrentSessionReactive()
                .map(s -> new CurrentIdentityResult(
                        s.subject(),
                        s.effectiveRoleCodes(),
                        s.mergedEffectivePermissions()));
    }

    /**
     * 响应式返回当前满血会话在受众业务系统获准调用的全部后端 API {@code operationId}。
     *
     * <p>职责：将满血会话有效 API 列表包装为 {@link ApiPermissionListResult}。
     * <p>GRASP：间接（Indirection）。
     *
     * @return 当前有效 API 操作列表单元素流
     */
    @Override
    public Mono<ApiPermissionListResult> listCurrentApiPermissionsReactive() {
        return loadCurrentSessionReactive()
                .map(s -> new ApiPermissionListResult(s.effectiveApiOperationIds()));
    }

    /**
     * 响应式判定当前满血会话能否调用指定后端 API {@code operationId}，并原样回显该标识。
     *
     * <p>职责：委托满血会话对象 {@link FullPowerUserSession#isApiOperationAllowed} 执行零 I/O Fail-closed 判定。
     * <p>GRASP：信息专家（Information Expert）。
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
                .map(session -> new ApiPermissionCheckResult(
                        operationId, session.isApiOperationAllowed(operationId)));
    }

    /**
     * 响应式判定当前满血会话是否拥有受众业务系统指定的有效 UI 权限短码。
     *
     * <p>职责：委托满血会话对象 {@link FullPowerUserSession#isUiPermissionAllowed} 执行零 I/O UI 权限判定。
     * <p>GRASP：信息专家（Information Expert）。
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
                .map(session -> new UiPermissionCheckResult(
                        permissionCode, session.isUiPermissionAllowed(permissionCode)));
    }

    /**
     * 响应式读取当前满血会话的可激活直接角色、已激活角色与动态约束状态（{@code SES-01}）。
     *
     * <p>职责：经 R2DBC 补齐角色与约束提示快照并在应用边界转换为 {@link SessionActiveRolesResult}。
     * <p>GRASP：保护变化（Protected Variations）。
     *
     * @return 会话激活角色与动态约束状态单元素流
     */
    @Override
    public Mono<SessionActiveRolesResult> getSessionActiveRolesReactive() {
        return loadCurrentSessionReactive()
                .flatMap(reactiveReadPort::buildSessionActiveRolesSnapshotReactive)
                .map(FullPowerIdentitySessionService::toActiveRolesResult);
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
     * 响应式执行无状态鉴权模拟检查（{@code POST /api/v1/authorization/evaluations}）：
     * 先执行零 I/O 入参快检，再通过 R2DBC 非阻塞加载三表 HMAC 验签且版本一致快照（最多重试 3 次），
     * 核验当前操作者管辖部门子树后调用纯函数 {@link AuthorizationSimulationPolicy#simulate} 产出结论（绝不改动真实会话）。
     *
     * <p>GRASP：信息专家（Information Expert）与高内聚（High Cohesion）。复用与 MVC 三范式完全一致的纯内存模拟规则。
     *
     * @param command 模拟鉴权输入命令
     * @return 单元素模拟鉴权检查结论流
     */
    @Override
    public Mono<AuthorizationEvaluationResult> evaluateAuthorizationReactive(AuthorizationSimulationCommand command) {
        if (command == null) {
            return Mono.error(new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "模拟鉴权请求不能为空"));
        }
        SimulationTargetQuery query = new SimulationTargetQuery(
                command.systemCode(),
                command.userId(),
                command.sessionId(),
                command.simulatedActiveRoleIds(),
                command.uiPermissionCode(),
                command.apiOperationId(),
                command.httpMethod(),
                command.requestPath(),
                command.traceId());
        try {
            simulationPolicy.validateQueryFast(query);
        } catch (BusinessException ex) {
            return Mono.error(ex);
        }
        return requireCurrentReactiveOperator()
                .flatMap(actor -> reactiveReadPort
                        .loadConsistentSimulationSnapshotReactive(query.systemCode(), query.userId(), query.sessionId())
                        .map(snapshot -> {
                            simulationPolicy.assertOperatorCanInspectUser(
                                    actor, snapshot.userId(), snapshot.userDepartmentPath());
                            return simulationPolicy.simulate(snapshot, query);
                        })
                        .map(report -> new AuthorizationEvaluationResult(
                                report.allowed(), report.reason(), report.traceId())));
    }

    /**
     * 优先从当前响应式安全上下文直接复用认证过滤器已校验装载的 {@link FullPowerUserSession}（消除同一次请求内的二次会话读取与二次数据库/Redis 访问）；
     * 若在脱离 WebFilter 的纯服务层单测中仅注入了 {@link OperatorContext}，则平稳回退至 {@link FullPowerReactiveSessionPort} 加载。
     *
     * @return 当前满血会话对象单元素流
     */
    private Mono<FullPowerUserSession> loadCurrentSessionReactive() {
        return ReactiveSecurityContextHolder.getContext()
                .map(SecurityContext::getAuthentication)
                .filter(auth -> auth != null && auth.getPrincipal() instanceof OperatorContext)
                .switchIfEmpty(Mono.error(new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "未登录或访问令牌缺失")))
                .flatMap(auth -> {
                    OperatorContext actor = (OperatorContext) auth.getPrincipal();
                    if (auth.getDetails() instanceof FullPowerUserSession verifiedSession
                            && verifiedSession.sessionId() == actor.sessionId()
                            && Objects.equals(verifiedSession.systemCode(), actor.audienceSystemCode())) {
                        return Mono.just(verifiedSession);
                    }
                    return reactiveSessionPort.loadFullPowerSessionReactive(
                            actor.sessionId(), actor.audienceSystemCode());
                });
    }

    /**
     * 从 {@link ReactiveSecurityContextHolder} 非阻塞提取当前已认证操作者上下文，未登录时发出 {@code UNAUTHENTICATED}。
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
