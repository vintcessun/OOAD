package com.xmu.rbac3.api.auth;

import cn.edu.xmu.clonefactory.CopyTo;
import cn.edu.xmu.clonefactory.util.CloneFactory;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.ApiPermissionCheckResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.ApiPermissionListResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.ChangePasswordCommand;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.CurrentIdentityResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.LoginCommand;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.LoginTokenResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.ReplaceSessionActiveRolesCommand;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.SessionActiveRolesResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.UiPermissionCheckResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentDirectoryQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.LookupUserResult;
import com.xmu.rbac3.service.port.log.AuditLogPort;
import com.xmu.rbac3.service.port.log.AuditLogPort.AuditLogItemView;
import com.xmu.rbac3.service.port.log.AuditLogPort.AuditLogPageView;
import com.xmu.rbac3.service.port.log.AuditLogPort.AuditLogSearchQuery;
import com.xmu.rbac3.service.port.log.AuditLogPort.AuditWriteDisposition;
import com.xmu.rbac3.service.port.log.AuditLogPort.ExternalAuditWriteCommand;
import com.xmu.rbac3.service.port.log.AuditLogPort.ExternalAuditWriteOutcome;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.OperatorContext;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 外部业务系统（{@code course-project-management}）统一认证、JWKS、会话角色切换、启用组织目录、幂等审计与可信服务解析共享 MVC 控制器。
 *
 * <p>严格遵守三范式共享 API 契约与 {@code CloneFactory} 编译期字段复制规范：
 * <ul>
 *   <li>仅依赖 {@code service.port.*} 入站与公共契约，{@code structured} / {@code ddd} / {@code fullpower} 零行修改无缝切换；</li>
 *   <li>所有 {@code /auth/*}、{@code /.well-known/jwks.json}、{@code /identity/*} 与 {@code /integration/*} 直接返回顶层无包裹 JSON，
 *       字节级对齐上游 {@code UnifiedIdentityClient}、{@code UnifiedAuditClient} 与 {@code CentralClient}。</li>
 * </ul>
 */
@RestController
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class ExternalAuthAndDirectoryController {

    private final IdentitySessionUseCase identitySessionUseCase;
    private final ExternalDirectoryUseCase externalDirectoryUseCase;
    private final AuditLogPort auditLogPort;
    private final CurrentOperatorProvider operatorProvider;
    private final JwtTokenPort jwtTokenPort;

    /**
     * 责任：注入统一认证会话用例、外部组织目录用例、权威审计端口、当前操作者读取端口与 JWKS 公钥读取端口。
     *
     * <p>GRASP：控制器与低耦合（Controller &amp; Low Coupling）。共享入口完全屏蔽底层具体后端范式差异。
     */
    public ExternalAuthAndDirectoryController(
            IdentitySessionUseCase identitySessionUseCase,
            ExternalDirectoryUseCase externalDirectoryUseCase,
            AuditLogPort auditLogPort,
            CurrentOperatorProvider operatorProvider,
            JwtTokenPort jwtTokenPort) {
        this.identitySessionUseCase = identitySessionUseCase;
        this.externalDirectoryUseCase = externalDirectoryUseCase;
        this.auditLogPort = auditLogPort;
        this.operatorProvider = operatorProvider;
        this.jwtTokenPort = jwtTokenPort;
    }

    /** 编译期由 {@code CloneFactory} 生成 {@code ExternalLoginDto -> LoginCommand} 静态复制。 */
    @CopyTo(LoginCommand.class)
    public record ExternalLoginDto(
            String username,
            String password,
            List<String> systems,
            String systemCode,
            List<Long> activeRoleIds
    ) {
    }

    /** 编译期由 {@code CloneFactory} 生成 {@code ChangePasswordDto -> ChangePasswordCommand} 静态复制。 */
    @CopyTo(ChangePasswordCommand.class)
    public record ChangePasswordDto(String oldPassword, String newPassword) {
    }

    /** 编译期由 {@code CloneFactory} 生成 {@code ReplaceSessionActiveRolesDto -> ReplaceSessionActiveRolesCommand} 静态复制。 */
    @CopyTo(ReplaceSessionActiveRolesCommand.class)
    public record ReplaceSessionActiveRolesDto(List<Long> roleIds, long version) {
    }

    /** 编译期由 {@code CloneFactory} 生成 {@code ExternalAuditWriteDto -> ExternalAuditWriteCommand} 静态复制。 */
    @CopyTo(ExternalAuditWriteCommand.class)
    public record ExternalAuditWriteDto(
            String requestId,
            String type,
            String objectType,
            String objectId,
            String target,
            Map<String, Object> before,
            Map<String, Object> after
    ) {
    }

    /** 内网可信课程后端权限集合返回结构（对齐 {@code CentralClient.Authorities}）。 */
    public record IntegrationAuthoritiesResult(List<String> authorities) {
    }

    /**
     * 责任：接收统一登录请求，使用编译期 {@link CloneFactory} 复制为 {@link LoginCommand} 并返回顶层令牌 JSON（{@code ID-02}）。
     *
     * <p>GRASP：控制器（Controller）。完成 HTTP 绑定与编译期 DTO 转换后直接委托入站用例。
     */
    @PostMapping("/auth/login")
    public LoginTokenResult login(@RequestBody ExternalLoginDto dto) {
        LoginCommand cmd = CloneFactory.copy(new LoginCommand(null, null, null, null, null), dto);
        return identitySessionUseCase.login(cmd);
    }

    /**
     * 责任：退出当前会话并持久化撤销当前令牌 {@code jti}（{@code ID-03}）。
     */
    @PostMapping("/auth/logout")
    public ResponseEntity<Void> logout(@RequestHeader(HttpHeaders.AUTHORIZATION) String authorization) {
        identitySessionUseCase.logoutCurrentSession(authorization);
        return ResponseEntity.noContent().build();
    }

    /**
     * 责任：修改本人密码（8–64 字符且 UTF-8 {@code <= 72} 字节）并撤销全部活动会话（{@code ID-03}）。
     */
    @PutMapping("/auth/me/password")
    public ResponseEntity<Void> changeMyPassword(@RequestBody ChangePasswordDto dto) {
        ChangePasswordCommand cmd = CloneFactory.copy(new ChangePasswordCommand(null, null), dto);
        identitySessionUseCase.changeMyPassword(cmd);
        return ResponseEntity.status(HttpStatus.NO_CONTENT).build();
    }

    /**
     * 责任：输出标准 RFC 7517 RS256 验签公钥集（{@code EXT-01}）。
     */
    @GetMapping("/.well-known/jwks.json")
    public Map<String, Object> getJwks() {
        return jwtTokenPort.publicJwks();
    }

    /**
     * 责任：查询当前会话主体、有效角色与目标系统有效权限短码并集（{@code ID-03}, {@code EXT-01}）。
     */
    @GetMapping("/auth/me")
    public CurrentIdentityResult getCurrentIdentity() {
        return identitySessionUseCase.getCurrentIdentity();
    }

    /**
     * 责任：查询当前会话在目标系统获准调用的全部后端 API {@code operationId}（{@code EXT-01}）。
     */
    @GetMapping("/auth/api-permissions")
    public ApiPermissionListResult listCurrentApiPermissions() {
        return identitySessionUseCase.listCurrentApiPermissions();
    }

    /**
     * 责任：判定当前会话能否调用指定 {@code operationId}，必须原样回显 {@code operationId}（{@code EXT-01}）。
     */
    @GetMapping("/auth/api-permissions/{operationId}")
    public ApiPermissionCheckResult checkCurrentApiPermission(@PathVariable String operationId) {
        return identitySessionUseCase.checkCurrentApiPermission(operationId);
    }

    /**
     * 责任：判定当前会话是否拥有目标系统指定 UI 权限短码（{@code EXT-01}）。
     */
    @GetMapping("/auth/permissions/{permission}")
    public UiPermissionCheckResult checkCurrentUiPermission(@PathVariable String permission) {
        return identitySessionUseCase.checkCurrentUiPermission(permission);
    }

    /**
     * 责任：查询当前会话可激活直接角色、已激活角色与动态会话约束提示（{@code SES-01}）。
     */
    @GetMapping("/auth/session/active-roles")
    public SessionActiveRolesResult getSessionActiveRoles() {
        return identitySessionUseCase.getSessionActiveRoles();
    }

    /**
     * 责任：切换当前会话激活直接角色子集，支持从 {@code 403 SESSION_ROLE_CONFLICT} 在线自救恢复（{@code SES-01}）。
     */
    @PutMapping("/auth/session/active-roles")
    public SessionActiveRolesResult replaceSessionActiveRoles(@RequestBody ReplaceSessionActiveRolesDto dto) {
        ReplaceSessionActiveRolesCommand cmd = CloneFactory.copy(
                new ReplaceSessionActiveRolesCommand(null, -1L), dto);
        return identitySessionUseCase.replaceSessionActiveRoles(cmd);
    }

    /**
     * 责任：逐层分页查询启用组织部门树，未传 {@code parentId} 且无 {@code keyword} 时返回根部门（{@code EXT-02}）。
     */
    @GetMapping("/auth/departments")
    public DepartmentPageResult listEnabledDepartments(
            @RequestParam(required = false) Long parentId,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        return externalDirectoryUseCase.listEnabledDepartments(
                new DepartmentDirectoryQuery(parentId, keyword, page, pageSize));
    }

    /**
     * 责任：分页检索指定启用部门下的活动用户（行级 HMAC 验签 + AES-256-GCM 解密）（{@code EXT-02}）。
     */
    @GetMapping("/auth/departments/{departmentId}/users")
    public DepartmentUserPageResult listEnabledDepartmentUsers(
            @PathVariable long departmentId,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "8") int pageSize) {
        return externalDirectoryUseCase.listEnabledDepartmentUsers(
                new DepartmentUserQuery(departmentId, keyword, page, pageSize));
    }

    /**
     * 责任：按永久不可变 {@code subject} 解析有效用户的工号/学号与姓名（{@code EXT-02}）。
     */
    @GetMapping("/auth/users/{userId}")
    public LookupUserResult lookupUserBySubject(@PathVariable("userId") String subject) {
        return externalDirectoryUseCase.lookupUserBySubject(subject);
    }

    /**
     * 责任：供内网可信课程后端（{@code UnifiedIdentityClient#lookupUser}）按永久不可变 {@code subject} 解析用户工号与姓名（公网网关阻断）。
     *
     * <p>GRASP：控制器（Controller）。安全过滤链完成服务密钥核验后委托同一目录查询用例执行解密验签读取。
     */
    @GetMapping("/identity/users/{userId}")
    public LookupUserResult lookupInternalIdentityUser(@PathVariable("userId") String subject) {
        return externalDirectoryUseCase.lookupUserBySubject(subject);
    }

    /**
     * 责任：供内网可信课程集成层（{@code CentralClient#authorities}）读取当前令牌在课程系统下的实时角色与权限短码集合（公网网关阻断）。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @GetMapping("/integration/authorities")
    public IntegrationAuthoritiesResult getIntegrationAuthorities() {
        return new IntegrationAuthoritiesResult(auditLogPort.resolveCurrentIntegrationAuthorities());
    }

    /**
     * 责任：接收接入业务系统（{@code UnifiedAuditClient#writeLog}）提交的同步幂等审计记录（{@code EXT-03}），
     * 首次写入返回 {@code 201 Created}，同 {@code requestId} 幂等重放返回 {@code 200 OK}。
     *
     * <p>GRASP：控制器（Controller）。采用编译期 {@link CloneFactory} 转换请求 DTO 并按幂等处置枚举映射标准 HTTP 状态码。
     */
    @PostMapping("/auth/audit-logs")
    public ResponseEntity<AuditLogItemView> writeExternalAuditLog(@RequestBody ExternalAuditWriteDto dto) {
        ExternalAuditWriteCommand cmd = CloneFactory.copy(
                new ExternalAuditWriteCommand(null, null, null, null, null, null, null), dto);
        ExternalAuditWriteOutcome outcome = auditLogPort.writeExternalAuditIdempotent(cmd);
        HttpStatus status = outcome.disposition() == AuditWriteDisposition.CREATED
                ? HttpStatus.CREATED
                : HttpStatus.OK;
        return ResponseEntity.status(status).body(outcome.item());
    }

    /**
     * 责任：供接入业务系统（{@code UnifiedAuditClient#queryLogs}）按当前令牌所属受众系统分页检索权威审计日志（{@code EXT-03}）。
     *
     * <p>GRASP：控制器（Controller）。自动将查询范围限定在当前令牌的 {@code aud} 业务系统之内，防止跨系统越权读取审计。
     */
    @GetMapping("/auth/audit-logs")
    public AuditLogPageView queryExternalAuditLogs(
            @RequestParam(required = false) String actor,
            @RequestParam(required = false) Long actorId,
            @RequestParam(required = false) String target,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String termId,
            @RequestParam(required = false) String courseId,
            @RequestParam(required = false) String classId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime to,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        OperatorContext current = operatorProvider.requireCurrentOperator();
        return auditLogPort.queryAuditLogs(new AuditLogSearchQuery(
                current.audienceSystemCode(),
                actor,
                actorId,
                target,
                type,
                termId,
                courseId,
                classId,
                from == null ? null : from.toInstant(),
                to == null ? null : to.toInstant(),
                page,
                pageSize));
    }
}
