package com.xmu.rbac3.service.port.authz;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 鉴权模拟检查（{@code POST /api/v1/authorization/evaluations}）与决策路径解释（{@code POST /api/v1/authorization/explanations}）入站用例契约（{@code AUTHZ-01}）。
 *
 * <p>设计边界：
 * <ul>
 *   <li>严格遵守审查红线 1（零控制耦合）：将轻量级「鉴权检查」与全路径「鉴权解释」拆分为两个语义独立的业务方法，绝不使用 {@code boolean explain} 标志位混合行为；</li>
 *   <li>严格遵守审查红线 6（纯契约端口）：100% 纯 JDK 接口与不可变记录契约，零 Spring/Jakarta 框架导入、零 HTTP 状态码耦合；</li>
 *   <li>模拟前后绝不修改任何真实会话记录（{@code sys_session} 版本号与已激活角色集合保持不变）。</li>
 * </ul>
 */
public interface AuthorizationSimulationUseCase {

    /**
     * 鉴权模拟检查与决策路径解释共用的不可变入参命令。
     *
     * @param systemCode             目标业务系统唯一编码
     * @param userId                 被模拟检查的目标用户主键 ID
     * @param sessionId              可选的参考会话主键 ID（未显式传 {@code simulatedActiveRoleIds} 时可按该会话已激活角色模拟）
     * @param simulatedActiveRoleIds 可选的候选模拟激活直接角色 ID 列表（{@code null} 表示未显式指定；空列表表示显式模拟零激活角色）
     * @param uiPermissionCode       可选的待核验 UI 菜单或按钮权限短码
     * @param apiOperationId         可选的待核验受控 API {@code operationId}
     * @param httpMethod             可选的按路径匹配时的 HTTP 方法
     * @param requestPath            可选的按路径匹配时的请求 URI 路径
     * @param traceId                由入口层生成并注入的请求全链路追踪号
     */
    record AuthorizationSimulationCommand(
            String systemCode,
            long userId,
            Long sessionId,
            List<Long> simulatedActiveRoleIds,
            String uiPermissionCode,
            String apiOperationId,
            String httpMethod,
            String requestPath,
            String traceId
    ) {
        /**
         * 对可选的模拟激活角色列表执行不可变防御性封装（保留 {@code null} 以区分“未指定”与“显式空激活集”）。
         *
         * <p>职责：确保命令对象在跨层传递时内部集合不可被外部篡改。
         */
        public AuthorizationSimulationCommand {
            simulatedActiveRoleIds = simulatedActiveRoleIds == null ? null : List.copyOf(simulatedActiveRoleIds);
        }
    }

    /**
     * 轻量级鉴权模拟检查结果（{@code POST /api/v1/authorization/evaluations}）。
     *
     * @param allowed 模拟判定是否获准放行
     * @param reason  中文判定结论摘要
     * @param traceId 全链路追踪号
     */
    record AuthorizationEvaluationResult(
            boolean allowed,
            String reason,
            String traceId
    ) {
        /**
         * 校验模拟检查结论关键字段非空。
         *
         * <p>职责：保证对外响应始终包含明确的中文判定原因。
         */
        public AuthorizationEvaluationResult {
            Objects.requireNonNull(reason, "reason must not be null");
        }
    }

    /**
     * 可激活直接角色摘要信息。
     *
     * @param id   角色主键 ID
     * @param code 角色唯一编码
     * @param name 角色中文名称
     */
    record SimulatedRoleSummary(long id, String code, String name) {
    }

    /**
     * 单步鉴权决策轨迹记录。
     *
     * @param stepCode  阶段编码
     * @param stepTitle 阶段中文标题
     * @param passed    该阶段校验是否通过
     * @param detail    该阶段详细中文推导依据
     */
    record DecisionStepTrace(
            String stepCode,
            String stepTitle,
            boolean passed,
            String detail
    ) {
    }

    /**
     * 完整五步鉴权决策路径解释结果（{@code POST /api/v1/authorization/explanations}）。
     *
     * @param allowed                            最终是否获准放行
     * @param reason                             顶层中文结论摘要
     * @param traceId                            全链路追踪号
     * @param systemCode                         目标业务系统编码
     * @param systemStatus                       目标业务系统启用状态
     * @param userId                             被查用户主键 ID
     * @param userSubject                        被查用户永久主体标识
     * @param userStatus                         被查用户账号状态
     * @param integrityVerified                  三表 HMAC-SHA256 完整性验签是否全部通过
     * @param activatableRoles                   被查用户当前直接指派的启用可激活角色列表
     * @param simulatedActiveRoleIds             本次模拟实际采用的直接激活角色 ID 列表
     * @param effectiveRoleCodes                 沿启用继承边展开后的有效角色编码列表
     * @param inheritancePathsByRole             各有效角色对应的全部启用继承路径（支撑菱形多路径溯源）
     * @param userRoleConstraintViolations       触发的用户-角色动态约束违规明细列表
     * @param rolePermissionConstraintViolations 触发的角色-权限约束违规明细列表
     * @param loginRootSatisfied                 目标系统顶层 {@code LOGIN} 根菜单是否有效满足
     * @param effectiveUiCodes                   经祖先目录/菜单启用链裁剪后的有效 UI 短码列表
     * @param matchedUiToApiMappings             命中的 {@code UI -> API} 映射推导链描述列表
     * @param decisionSteps                      按五阶段顺序排列的完整决策轨迹
     */
    record AuthorizationExplanationResult(
            boolean allowed,
            String reason,
            String traceId,
            String systemCode,
            String systemStatus,
            long userId,
            String userSubject,
            String userStatus,
            boolean integrityVerified,
            List<SimulatedRoleSummary> activatableRoles,
            List<Long> simulatedActiveRoleIds,
            List<String> effectiveRoleCodes,
            Map<String, List<List<String>>> inheritancePathsByRole,
            List<String> userRoleConstraintViolations,
            List<String> rolePermissionConstraintViolations,
            boolean loginRootSatisfied,
            List<String> effectiveUiCodes,
            List<String> matchedUiToApiMappings,
            List<DecisionStepTrace> decisionSteps
    ) {
        /**
         * 对决策路径解释结果的全部列表与映射执行防御性不可变封装。
         *
         * <p>职责：杜绝调用方修改解释轨迹内部集合。
         */
        public AuthorizationExplanationResult {
            Objects.requireNonNull(reason, "reason must not be null");
            activatableRoles = List.copyOf(activatableRoles);
            simulatedActiveRoleIds = List.copyOf(simulatedActiveRoleIds);
            effectiveRoleCodes = List.copyOf(effectiveRoleCodes);
            inheritancePathsByRole = Map.copyOf(inheritancePathsByRole);
            userRoleConstraintViolations = List.copyOf(userRoleConstraintViolations);
            rolePermissionConstraintViolations = List.copyOf(rolePermissionConstraintViolations);
            effectiveUiCodes = List.copyOf(effectiveUiCodes);
            matchedUiToApiMappings = List.copyOf(matchedUiToApiMappings);
            decisionSteps = List.copyOf(decisionSteps);
        }
    }

    /**
     * 执行无副作用的鉴权模拟检查（{@code POST /api/v1/authorization/evaluations}），仅返回 {@code allowed}、{@code reason} 与 {@code traceId}。
     *
     * @param command 模拟鉴权输入命令
     * @return 模拟鉴权检查结论
     */
    AuthorizationEvaluationResult evaluateAuthorization(AuthorizationSimulationCommand command);

    /**
     * 执行无副作用的完整鉴权决策路径解释（{@code POST /api/v1/authorization/explanations}），返回五阶段判定依据与溯源路径。
     *
     * @param command 模拟鉴权输入命令
     * @return 完整五阶段鉴权决策路径解释结果
     */
    AuthorizationExplanationResult explainAuthorization(AuthorizationSimulationCommand command);
}
