package com.xmu.rbac3.api.role;

import cn.edu.xmu.clonefactory.CopyTo;
import cn.edu.xmu.clonefactory.util.CloneFactory;
import com.xmu.rbac3.api.common.ApiResponsesAndExceptionAdvice.AdminEnvelope;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.AddRoleInheritanceCommand;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.GlobalRoleHierarchyResult;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RemoveRoleInheritanceCommand;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.ReplaceRoleUiGrantsCommand;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RoleSystemGrantViewResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 共享 HTTP 入口：全局角色继承图与角色多系统直接 UI 赋权 Controller。
 *
 * <p>仅依赖 {@link RoleHierarchyGrantUseCase} 入站契约，并使用课程编译期 {@code CloneFactory} 生成请求 DTO -> Command 复制，
 * 路径主键严格取自 {@code @PathVariable}，杜绝客户端请求体篡改目标资源标识。
 */
@RestController
@RequestMapping("/api/v1")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class RoleHierarchyGrantController {

    private final RoleHierarchyGrantUseCase roleHierarchyGrantUseCase;

    /**
     * 装配跨三套后端实现共享的角色继承与系统赋权入站用例契约。
     *
     * <p>职责：持有稳定入站接口，零感知底层采用 structured、ddd 还是 fullpower 范式。
     * <p>GRASP：控制器（Controller）与多态（Polymorphism）。
     *
     * @param roleHierarchyGrantUseCase 角色继承与系统赋权用例接口
     */
    public RoleHierarchyGrantController(RoleHierarchyGrantUseCase roleHierarchyGrantUseCase) {
        this.roleHierarchyGrantUseCase = roleHierarchyGrantUseCase;
    }

    /**
     * 添加继承边请求 DTO（使用编译期 {@code @CopyTo} 生成 {@code CloneFactory.copy(defaultCommand, dto)}）。
     */
    @CopyTo(AddRoleInheritanceCommand.class)
    public record AddInheritanceEdgeDto(
            @Positive long seniorRoleId,
            @Positive long juniorRoleId
    ) {
    }

    /**
     * 整组替换角色系统直接 UI 授权的请求 DTO。
     */
    public record ReplaceRoleGrantsDto(@NotNull Set<Long> uiResourceIds) {
    }

    /**
     * 查询全局角色节点列表与全部有向继承边。
     *
     * <p>职责：委托用例接口读取全局角色继承 DAG 并封装为管理端统一信封。
     * <p>GRASP：控制器（Controller）。
     *
     * @return 全局角色继承 DAG 响应信封
     */
    @GetMapping("/role-hierarchy")
    public AdminEnvelope<GlobalRoleHierarchyResult> getGlobalHierarchy() {
        return AdminEnvelope.of(roleHierarchyGrantUseCase.getGlobalRoleHierarchy());
    }

    /**
     * 添加一条全局角色继承边（{@code seniorRoleId -> juniorRoleId}）并返回刷新后的完整继承图视图。
     *
     * <p>职责：校验请求体正整数边界，经编译期 {@link CloneFactory} 转换为命令执行加边，再返回最新 DAG 状态。
     * <p>GRASP：控制器（Controller）。
     *
     * @param dto 包含上下级角色 ID 的请求体
     * @return 201 Created 及更新后的全局角色继承 DAG 信封
     */
    @PostMapping("/role-hierarchy/edges")
    @ResponseStatus(HttpStatus.CREATED)
    public AdminEnvelope<GlobalRoleHierarchyResult> addInheritanceEdge(
            @Valid @RequestBody AddInheritanceEdgeDto dto) {
        AddRoleInheritanceCommand cmd = CloneFactory.copy(new AddRoleInheritanceCommand(0L, 0L), dto);
        roleHierarchyGrantUseCase.addRoleInheritance(cmd);
        return AdminEnvelope.of(roleHierarchyGrantUseCase.getGlobalRoleHierarchy());
    }

    /**
     * 从全局角色继承图中移除指定的有向继承边。
     *
     * <p>职责：提取路径中的上下级角色 ID 并转交 {@link RoleHierarchyGrantUseCase#removeRoleInheritance}。
     * <p>GRASP：控制器（Controller）。
     *
     * @param seniorRoleId 上级角色主键 ID
     * @param juniorRoleId 下级角色主键 ID
     */
    @DeleteMapping("/role-hierarchy/edges/{seniorRoleId}/{juniorRoleId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeInheritanceEdge(
            @PathVariable long seniorRoleId,
            @PathVariable long juniorRoleId) {
        roleHierarchyGrantUseCase.removeRoleInheritance(new RemoveRoleInheritanceCommand(seniorRoleId, juniorRoleId));
    }

    /**
     * 查询角色在指定业务系统的直接 UI 授权、有效展开、自动推导 API 与多路径溯源，同时在 HTTP 响应头输出强 {@code ETag}。
     *
     * <p>职责：将领域计算的强 {@code ETag} 绑定到标准 HTTP {@code ETag} 响应头，支撑后续 {@code If-Match} 并发写校验。
     * <p>GRASP：控制器（Controller）。
     *
     * @param roleId     角色主键 ID
     * @param systemCode 业务系统唯一编码
     * @return 携带 {@code ETag} 响应头的角色赋权视图实体
     */
    @GetMapping("/roles/{roleId}/grants/{systemCode}")
    public ResponseEntity<AdminEnvelope<RoleSystemGrantViewResult>> getRoleSystemGrants(
            @PathVariable long roleId,
            @PathVariable String systemCode) {
        RoleSystemGrantViewResult view = roleHierarchyGrantUseCase.getRoleSystemGrants(roleId, systemCode);
        return ResponseEntity.ok()
                .header(HttpHeaders.ETAG, view.strongEtag())
                .body(AdminEnvelope.of(view));
    }

    /**
     * 携带 {@code If-Match} 请求头整组替换角色在指定业务系统的直接 UI 资源授权，并在响应头回写新强 {@code ETag}。
     *
     * <p>职责：严格以路径参数 {@code roleId}、{@code systemCode} 与请求头 {@code If-Match} 组装替换命令并委托用例执行。
     * <p>GRASP：控制器（Controller）。
     *
     * @param roleId     角色主键 ID
     * @param systemCode 业务系统唯一编码
     * @param ifMatch    {@code If-Match} 强版本标签请求头
     * @param dto        目标直接 UI 资源 ID 集合请求体
     * @return 携带最新 {@code ETag} 响应头的更新后赋权视图实体
     */
    @PutMapping("/roles/{roleId}/grants/{systemCode}")
    public ResponseEntity<AdminEnvelope<RoleSystemGrantViewResult>> replaceRoleSystemGrants(
            @PathVariable long roleId,
            @PathVariable String systemCode,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Valid @RequestBody ReplaceRoleGrantsDto dto) {
        RoleSystemGrantViewResult updated = roleHierarchyGrantUseCase.replaceRoleSystemGrants(
                new ReplaceRoleUiGrantsCommand(roleId, systemCode, ifMatch, dto.uiResourceIds()));
        return ResponseEntity.ok()
                .header(HttpHeaders.ETAG, updated.strongEtag())
                .body(AdminEnvelope.of(updated));
    }
}
