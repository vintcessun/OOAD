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
 * 链路一共享 HTTP 入口：全局角色继承图与角色多系统直接 UI 赋权 Controller。
 *
 * <p>仅依赖 {@link RoleHierarchyGrantUseCase} 入站契约，并使用课程编译期 {@code CloneFactory} 生成请求 DTO -> Command 复制，
 * 路径主键严格取自 {@code @PathVariable}，杜绝客户端请求体篡改身份。
 */
@RestController
@RequestMapping("/api/v1")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class RoleHierarchyGrantController {

    private final RoleHierarchyGrantUseCase roleHierarchyGrantUseCase;

    public RoleHierarchyGrantController(RoleHierarchyGrantUseCase roleHierarchyGrantUseCase) {
        this.roleHierarchyGrantUseCase = roleHierarchyGrantUseCase;
    }

    /** 使用编译期 {@code @CopyTo} 生成 {@code CloneFactory.copy(defaultCommand, dto)}。 */
    @CopyTo(AddRoleInheritanceCommand.class)
    public record AddInheritanceEdgeDto(
            @Positive long seniorRoleId,
            @Positive long juniorRoleId
    ) {
    }

    public record ReplaceRoleGrantsDto(@NotNull Set<Long> uiResourceIds) {
    }

    @GetMapping("/role-hierarchy")
    public AdminEnvelope<GlobalRoleHierarchyResult> getGlobalHierarchy() {
        return AdminEnvelope.of(roleHierarchyGrantUseCase.getGlobalRoleHierarchy());
    }

    @PostMapping("/role-hierarchy/edges")
    @ResponseStatus(HttpStatus.CREATED)
    public AdminEnvelope<GlobalRoleHierarchyResult> addInheritanceEdge(
            @Valid @RequestBody AddInheritanceEdgeDto dto) {
        AddRoleInheritanceCommand cmd = CloneFactory.copy(new AddRoleInheritanceCommand(0L, 0L), dto);
        roleHierarchyGrantUseCase.addRoleInheritance(cmd);
        return AdminEnvelope.of(roleHierarchyGrantUseCase.getGlobalRoleHierarchy());
    }

    @DeleteMapping("/role-hierarchy/edges/{seniorRoleId}/{juniorRoleId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeInheritanceEdge(
            @PathVariable long seniorRoleId,
            @PathVariable long juniorRoleId) {
        roleHierarchyGrantUseCase.removeRoleInheritance(new RemoveRoleInheritanceCommand(seniorRoleId, juniorRoleId));
    }

    @GetMapping("/roles/{roleId}/grants/{systemCode}")
    public ResponseEntity<AdminEnvelope<RoleSystemGrantViewResult>> getRoleSystemGrants(
            @PathVariable long roleId,
            @PathVariable String systemCode) {
        RoleSystemGrantViewResult view = roleHierarchyGrantUseCase.getRoleSystemGrants(roleId, systemCode);
        return ResponseEntity.ok()
                .header(HttpHeaders.ETAG, view.strongEtag())
                .body(AdminEnvelope.of(view));
    }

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
