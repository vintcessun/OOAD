package com.xmu.rbac3.service.shared.policy;

import com.xmu.rbac3.service.port.constraint.ConstraintRuleEngine;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintDimension;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluationContext;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintViolationDetail;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.EnforcementPhase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.AuthorizationSimulationInputSnapshot;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.SimulationApiRouteSpec;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.SimulationRoleMeta;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms.UiNodeSpec;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 无状态、纯内存、100% 纯 JDK 的鉴权模拟检查与五步决策路径解释领域策略（{@code AUTHZ-01}）。
 *
 * <p>设计意图：
 * <ul>
 *   <li>将“已验签一致快照 + 候选激活角色 + 目标权限/路由 -> 判定结论与五步解释链”提炼为零 I/O 纯函数，
 *       使 {@code structured}、{@code ddd}、{@code fullpower}（MVC）与 {@code fullpower}（WebFlux+R2DBC）四种实现 100% 共用同一判定核；</li>
 *   <li>绝对不引用任何入站 {@code *UseCase} DTO、Spring 组件注解或线程上下文，产出纯领域值对象 {@link SimulationDecisionReport}；</li>
 *   <li>精确覆盖四类核心拒绝原因链：① 祖先 {@code DIRECTORY}（或祖先菜单）停用截断、② 缺少顶层 {@code LOGIN} 根菜单权限、
 *       ③ 触发 {@code DSD} / {@code DYNAMIC_CO} / 会话基数或角色权限约束、④ 受保护 API 缺少 {@code UI <-> API} 映射。</li>
 * </ul>
 */
public final class AuthorizationSimulationPolicy {

    private final ConstraintRuleEngine constraintRuleEngine;

    /**
     * 注入多态约束评估引擎契约以在模拟鉴权时复用 {@code USER_ROLE} 与 {@code ROLE_PERMISSION} 约束规则。
     *
     * <p>职责：持有纯接口约束评估引擎，保证模拟检查与真实会话执行的动态/权限约束语义 100% 一致。
     * <p>GRASP：信息专家（Information Expert）与多态（Polymorphism）。
     *
     * @param constraintRuleEngine 多态约束评估引擎契约
     */
    public AuthorizationSimulationPolicy(ConstraintRuleEngine constraintRuleEngine) {
        this.constraintRuleEngine = Objects.requireNonNull(constraintRuleEngine, "constraintRuleEngine must not be null");
    }

    /**
     * 领域层纯粹的模拟鉴权请求规约（零 {@code *UseCase} DTO 依赖，供 DDD 与 FullPower 领域层直接传递）。
     *
     * @param systemCode             目标业务系统唯一编码
     * @param userId                 目标用户主键 ID
     * @param sessionId              可选参考会话 ID
     * @param simulatedActiveRoleIds 可选显式模拟激活直接角色列表（{@code null} 表示未显式传入）
     * @param uiPermissionCode       可选待核验 UI 权限短码
     * @param apiOperationId         可选待核验 API {@code operationId}
     * @param httpMethod             可选 HTTP 动词
     * @param requestPath            可选请求 URI 路径
     * @param traceId                请求全链路追踪号
     */
    public record SimulationTargetQuery(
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
         * 防御性复制可选模拟激活角色列表。
         */
        public SimulationTargetQuery {
            simulatedActiveRoleIds = simulatedActiveRoleIds == null ? null : List.copyOf(simulatedActiveRoleIds);
        }
    }

    /**
     * 纯领域可激活角色条目。
     *
     * @param id   角色主键 ID
     * @param code 角色编码
     * @param name 角色中文名称
     */
    public record DomainRoleItem(long id, String code, String name) {
    }

    /**
     * 纯领域单步决策解释轨迹。
     *
     * @param stepCode  阶段编码
     * @param stepTitle 阶段中文标题
     * @param passed    是否通过
     * @param detail    中文推导说明
     */
    public record DomainDecisionStep(String stepCode, String stepTitle, boolean passed, String detail) {
    }

    /**
     * 纯领域完整模拟鉴权报告（可零损耗投影为轻量级 {@code evaluations} 结果或完整五阶段 {@code explanations} 结果）。
     *
     * @param allowed                            最终是否允许
     * @param reason                             顶层中文结论原因
     * @param traceId                            全链路追踪号
     * @param systemCode                         目标系统编码
     * @param systemStatus                       目标系统状态
     * @param userId                             被查用户 ID
     * @param userSubject                        被查用户永久主体标识
     * @param userStatus                         被查用户状态
     * @param integrityVerified                  三表 HMAC 完整性校验通过标记
     * @param activatableRoles                   用户直接指派且启用的角色摘要列表
     * @param simulatedActiveRoleIds             本次模拟实际采用的直接激活角色 ID 列表
     * @param effectiveRoleCodes                 展开后的有效角色编码列表
     * @param inheritancePathsByRole             各有效角色的全部启用继承路径
     * @param userRoleConstraintViolations       用户-角色动态约束违规消息列表
     * @param rolePermissionConstraintViolations 角色-权限约束违规消息列表
     * @param loginRootSatisfied                 顶层 {@code LOGIN} 根菜单是否有效满足
     * @param effectiveUiCodes                   有效 UI 短码列表
     * @param matchedUiToApiMappings             命中的 {@code UI -> API} 推导链列表
     * @param decisionSteps                      五阶段完整决策步骤列表
     */
    public record SimulationDecisionReport(
            boolean allowed,
            String reason,
            String traceId,
            String systemCode,
            String systemStatus,
            long userId,
            String userSubject,
            String userStatus,
            boolean integrityVerified,
            List<DomainRoleItem> activatableRoles,
            List<Long> simulatedActiveRoleIds,
            List<String> effectiveRoleCodes,
            Map<String, List<List<String>>> inheritancePathsByRole,
            List<String> userRoleConstraintViolations,
            List<String> rolePermissionConstraintViolations,
            boolean loginRootSatisfied,
            List<String> effectiveUiCodes,
            List<String> matchedUiToApiMappings,
            List<DomainDecisionStep> decisionSteps
    ) {
        /**
         * 防御性复制报告内全部集合与映射，确保输出完全不可变。
         */
        public SimulationDecisionReport {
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
     * 执行零 I/O 前置入参快检（Fail-fast）：校验 {@code systemCode}、{@code userId} 及至少指定一种模拟目标。
     *
     * <p>职责：在申请任何数据库连接或快照读取前拒绝非法参数，遵守审查红线 4。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param query 模拟鉴权查询规约
     */
    public void validateQueryFast(SimulationTargetQuery query) {
        if (query == null || query.systemCode() == null || query.systemCode().isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "systemCode 不能为空");
        }
        if (query.userId() <= 0) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "userId 必须为正整数");
        }
        if (query.sessionId() != null && query.sessionId() <= 0) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "sessionId 若提供则必须为正整数");
        }
        boolean hasUi = hasText(query.uiPermissionCode());
        boolean hasApiOp = hasText(query.apiOperationId());
        boolean hasMethod = hasText(query.httpMethod());
        boolean hasPath = hasText(query.requestPath());
        if (hasMethod != hasPath) {
            throw new BusinessException(
                    BusinessErrorCode.INVALID_ARGUMENT, "按 HTTP 路由模拟检查时必须同时提供 httpMethod 与 requestPath");
        }
        if (!hasUi && !hasApiOp && !hasMethod) {
            throw new BusinessException(
                    BusinessErrorCode.INVALID_ARGUMENT,
                    "必须至少指定 uiPermissionCode、apiOperationId 或 (httpMethod + requestPath) 之一作为模拟目标");
        }
    }

    /**
     * 校验当前操作者是否有权代查被模拟用户（必须为操作者本人或位于操作者管辖部门子树内）。
     *
     * <p>职责：执行 {@code AUTHZ-01} 对象范围前置规则，越出管辖子树代查立即返回 {@code 403 FORBIDDEN}。
     * <p>GRASP：信息专家（Information Expert）。依据操作者与目标用户的物化部门路径前缀判定管理管辖权。
     *
     * @param actor                  当前认证操作者上下文
     * @param targetUserId           被模拟用户主键 ID
     * @param targetUserDeptPath     被模拟用户归属部门物化路径
     */
    public void assertOperatorCanInspectUser(
            OperatorContext actor,
            long targetUserId,
            String targetUserDeptPath) {
        Objects.requireNonNull(actor, "actor must not be null");
        if (actor.userId() == targetUserId) {
            return;
        }
        String actorDeptPath = actor.departmentPath();
        if (actorDeptPath == null
                || actorDeptPath.isBlank()
                || targetUserDeptPath == null
                || !targetUserDeptPath.startsWith(actorDeptPath)) {
            throw new BusinessException(
                    BusinessErrorCode.FORBIDDEN,
                    "越出当前操作者管辖部门子树，禁止代查非管辖范围用户的鉴权状态");
        }
    }

    /**
     * 在纯内存中对已验签的版本一致性快照执行完整五阶段模拟鉴权与决策路径推导（绝不产生任何 I/O 或会话状态变更）。
     *
     * <p>职责：依次校验①系统与用户状态、②直接指派角色激活合法性与菱形继承展开、③目标系统已开启的 {@code USER_ROLE}
     * 与 {@code ROLE_PERMISSION} 约束、④顶层 {@code LOGIN} 根菜单与祖先目录启用链、⑤目标 UI 短码或 {@code UI <-> API} 映射命中情况。
     * <p>GRASP：信息专家（Information Expert）与高内聚（High Cohesion）。将全部鉴权规则收敛为可独立单测的确定性纯函数。
     *
     * @param snapshot 经三表 HMAC 验签与版本一致性校验的纯内存输入快照
     * @param query    模拟鉴权目标查询规约
     * @return 不可变的五阶段模拟鉴权报告
     */
    public SimulationDecisionReport simulate(
            AuthorizationSimulationInputSnapshot snapshot,
            SimulationTargetQuery query) {
        validateQueryFast(query);
        Objects.requireNonNull(snapshot, "snapshot must not be null");

        List<DomainDecisionStep> steps = new ArrayList<>();
        Set<Long> enabledRoleIds = snapshot.enabledRoleIds();
        Map<Long, SimulationRoleMeta> rolesById = snapshot.rolesById();

        List<Long> directEnabledRoleIds = snapshot.verifiedUserDirectRoleIds().stream()
                .filter(enabledRoleIds::contains)
                .distinct()
                .toList();
        List<DomainRoleItem> activatableRoles = directEnabledRoleIds.stream()
                .map(rolesById::get)
                .filter(Objects::nonNull)
                .map(r -> new DomainRoleItem(r.id(), r.code(), r.name()))
                .toList();

        // 阶段 1：系统与用户启用状态 + 三表 HMAC 完整性（篡改已在快照读取阶段 Fail-closed 503，此处记录验签通过）
        boolean sysEnabled = "ENABLED".equals(snapshot.systemStatus());
        boolean userActive = "ACTIVE".equals(snapshot.userStatus());
        if (!sysEnabled || !userActive) {
            String statusReason = !sysEnabled
                    ? "拒绝访问：目标业务系统「" + snapshot.systemCode() + "」处于停用状态（" + snapshot.systemStatus() + "）"
                    : "拒绝访问：被查用户「" + snapshot.userSubject() + "」处于非活动状态（" + snapshot.userStatus() + "）";
            steps.add(new DomainDecisionStep("STAGE_1_STATUS_AND_HMAC", "系统与用户状态及三表 HMAC 校验", false, statusReason));
            return new SimulationDecisionReport(
                    false,
                    statusReason,
                    query.traceId(),
                    snapshot.systemCode(),
                    snapshot.systemStatus(),
                    snapshot.userId(),
                    snapshot.userSubject(),
                    snapshot.userStatus(),
                    true,
                    activatableRoles,
                    List.of(),
                    List.of(),
                    Map.of(),
                    List.of(),
                    List.of(),
                    false,
                    List.of(),
                    List.of(),
                    steps);
        }
        steps.add(new DomainDecisionStep(
                "STAGE_1_STATUS_AND_HMAC",
                "系统与用户状态及三表 HMAC 校验",
                true,
                "系统「" + snapshot.systemCode() + "」启用、用户「" + snapshot.userSubject() + "」活动，三表 HMAC-SHA256 验签通过"));

        // 阶段 2：确定模拟激活直接角色集合并校验“仅允许激活直接指派且启用的角色”，展开全局继承闭包与菱形多路径
        List<Long> chosenDirectRoleIds;
        if (query.simulatedActiveRoleIds() != null) {
            chosenDirectRoleIds = query.simulatedActiveRoleIds().stream().distinct().toList();
            Set<Long> directAssignedAll = new LinkedHashSet<>(snapshot.verifiedUserDirectRoleIds());
            List<Long> notDirectlyAssigned = chosenDirectRoleIds.stream()
                    .filter(rid -> !directAssignedAll.contains(rid))
                    .toList();
            if (!notDirectlyAssigned.isEmpty()) {
                String msg = "拒绝访问：模拟激活集合包含未直接指派给该用户的角色 " + notDirectlyAssigned + "（禁止直接激活未指派或仅继承子角色）";
                steps.add(new DomainDecisionStep("STAGE_2_ROLE_ACTIVATION_AND_DAG", "模拟激活角色校验与继承图展开", false, msg));
                return buildStoppedReport(false, msg, query, snapshot, activatableRoles, chosenDirectRoleIds,
                        List.of(), Map.of(), List.of(), List.of(), false, List.of(), steps);
            }
            List<Long> disabledChosen = chosenDirectRoleIds.stream()
                    .filter(rid -> !enabledRoleIds.contains(rid))
                    .toList();
            if (!disabledChosen.isEmpty()) {
                String msg = "拒绝访问：模拟激活集合包含已停用角色 " + disabledChosen;
                steps.add(new DomainDecisionStep("STAGE_2_ROLE_ACTIVATION_AND_DAG", "模拟激活角色校验与继承图展开", false, msg));
                return buildStoppedReport(false, msg, query, snapshot, activatableRoles, chosenDirectRoleIds,
                        List.of(), Map.of(), List.of(), List.of(), false, List.of(), steps);
            }
        } else if (snapshot.sessionRecordedRoleIds() != null) {
            Set<Long> directEnabledSet = new LinkedHashSet<>(directEnabledRoleIds);
            chosenDirectRoleIds = snapshot.sessionRecordedRoleIds().stream()
                    .filter(directEnabledSet::contains)
                    .distinct()
                    .toList();
        } else {
            chosenDirectRoleIds = directEnabledRoleIds;
        }

        if (chosenDirectRoleIds.isEmpty()) {
            String msg = "拒绝访问：当前模拟激活的直接角色集合为空，未激活任何启用角色";
            steps.add(new DomainDecisionStep("STAGE_2_ROLE_ACTIVATION_AND_DAG", "模拟激活角色校验与继承图展开", false, msg));
            return buildStoppedReport(false, msg, query, snapshot, activatableRoles, List.of(),
                    List.of(), Map.of(), List.of(), List.of(), false, List.of(), steps);
        }

        Set<Long> closureRoleIds = RbacDerivationAlgorithms.computeEnabledClosure(
                chosenDirectRoleIds, enabledRoleIds, snapshot.globalAdjacency());
        List<String> effectiveRoleCodes = closureRoleIds.stream()
                .map(rolesById::get)
                .filter(Objects::nonNull)
                .map(SimulationRoleMeta::code)
                .toList();
        Map<String, List<List<String>>> inheritancePathsByRole = buildInheritancePathsByRoleCode(
                chosenDirectRoleIds, enabledRoleIds, snapshot.globalAdjacency(), rolesById);
        steps.add(new DomainDecisionStep(
                "STAGE_2_ROLE_ACTIVATION_AND_DAG",
                "模拟激活角色校验与继承图展开",
                true,
                "模拟激活直接角色 " + chosenDirectRoleIds + "，沿启用继承边展开有效角色闭包 " + effectiveRoleCodes));

        // 阶段 3：评估目标系统已开启的 USER_ROLE 动态会话约束（DSD / DYNAMIC_CO / SESSION_ROLE_COUNT）与 ROLE_PERMISSION 约束
        Set<Long> activeDirectSet = new LinkedHashSet<>(chosenDirectRoleIds);
        ConstraintEvaluationContext dynCtx = new ConstraintEvaluationContext(
                snapshot.systemCode(),
                enabledRoleIds,
                Map.of(),
                Map.of(),
                Map.of(),
                activeDirectSet,
                closureRoleIds);
        List<ConstraintViolationDetail> userRoleViolations = constraintRuleEngine.evaluateRules(
                snapshot.enabledSwitchCategories(),
                snapshot.systemRules(),
                EnforcementPhase.DYNAMIC_SESSION,
                dynCtx);

        Map<Long, Set<Long>> effectiveUiByRoleInSystem = computePerRoleEffectiveUiMap(
                enabledRoleIds, snapshot.globalAdjacency(), snapshot.uiNodes(), snapshot.verifiedDirectGrantsByRole());
        ConstraintEvaluationContext rpCtx = new ConstraintEvaluationContext(
                snapshot.systemCode(),
                enabledRoleIds,
                Map.of(),
                Map.of(),
                effectiveUiByRoleInSystem,
                activeDirectSet,
                closureRoleIds);
        List<ConstraintViolationDetail> rolePermViolations = constraintRuleEngine.evaluateRules(
                snapshot.enabledSwitchCategories(),
                snapshot.systemRules().stream()
                        .filter(r -> r.dimension() == ConstraintDimension.ROLE_PERMISSION
                                && filterMatchesClosureRoles(r.targetRoleId(), closureRoleIds))
                        .toList(),
                EnforcementPhase.STATIC_MUTATION,
                rpCtx);

        List<String> urViolationMsgs = userRoleViolations.stream()
                .map(v -> v.ruleCode() + " [" + v.key().scope() + "]: " + v.messageZh())
                .toList();
        List<String> rpViolationMsgs = rolePermViolations.stream()
                .map(v -> v.ruleCode() + " [" + v.key().scope() + "]: " + v.messageZh())
                .toList();

        if (!urViolationMsgs.isEmpty() || !rpViolationMsgs.isEmpty()) {
            List<String> allViolations = new ArrayList<>(urViolationMsgs);
            allViolations.addAll(rpViolationMsgs);
            String msg = "拒绝访问：触发 RBAC2 约束违规 — " + String.join("；", allViolations);
            steps.add(new DomainDecisionStep("STAGE_3_RBAC2_CONSTRAINTS", "系统 RBAC2 用户-角色与角色-权限约束核验", false, msg));
            return buildStoppedReport(false, msg, query, snapshot, activatableRoles, chosenDirectRoleIds,
                    effectiveRoleCodes, inheritancePathsByRole, urViolationMsgs, rpViolationMsgs, false, List.of(), steps);
        }
        steps.add(new DomainDecisionStep(
                "STAGE_3_RBAC2_CONSTRAINTS",
                "系统 RBAC2 用户-角色与角色-权限约束核验",
                true,
                "目标系统已开启的 USER_ROLE 动态约束与 ROLE_PERMISSION 约束全部校验通过"));

        // 阶段 4：检查顶层 LOGIN 根菜单及祖先目录/菜单启用链
        Map<Long, UiNodeSpec> uiNodes = snapshot.uiNodes();
        Set<Long> rawGrantedUiIds = new LinkedHashSet<>();
        for (Long rid : closureRoleIds) {
            rawGrantedUiIds.addAll(snapshot.verifiedDirectGrantsByRole().getOrDefault(rid, Set.of()));
        }

        UiNodeSpec loginRoot = findTopLevelLoginMenu(uiNodes);
        boolean loginRootSatisfied = loginRoot != null && loginRoot.isEnabled() && rawGrantedUiIds.contains(loginRoot.id());
        if (!loginRootSatisfied) {
            String loginReason = loginRoot == null
                    ? "拒绝访问：目标系统未配置顶层 LOGIN 根菜单"
                    : (!loginRoot.isEnabled()
                            ? "拒绝访问：目标系统顶层 LOGIN 根菜单已停用，整棵权限树失效"
                            : "拒绝访问：缺少目标系统顶层 LOGIN 根菜单权限授权，所有下属菜单与按钮不生效");
            steps.add(new DomainDecisionStep("STAGE_4_LOGIN_ROOT_AND_UI_TREE", "顶层 LOGIN 根菜单与祖先目录启用链核验", false, loginReason));
            return buildStoppedReport(false, loginReason, query, snapshot, activatableRoles, chosenDirectRoleIds,
                    effectiveRoleCodes, inheritancePathsByRole, urViolationMsgs, rpViolationMsgs, false, List.of(), steps);
        }

        Set<Long> effectiveUiIds = RbacDerivationAlgorithms.computeEffectiveUiIds(rawGrantedUiIds, uiNodes);
        List<String> effectiveUiCodes = effectiveUiIds.stream()
                .map(uiNodes::get)
                .filter(Objects::nonNull)
                .map(UiNodeSpec::code)
                .toList();
        steps.add(new DomainDecisionStep(
                "STAGE_4_LOGIN_ROOT_AND_UI_TREE",
                "顶层 LOGIN 根菜单与祖先目录启用链核验",
                true,
                "顶层 LOGIN 根菜单有效满足，经祖先目录/菜单启用链裁剪后得出有效 UI 短码 " + effectiveUiCodes));

        // 阶段 5：目标 UI 短码或 UI <-> API 映射推导命中判定
        List<String> matchedMappings = new ArrayList<>();
        boolean uiCheckAllowed = true;
        String uiFailureReason = null;
        if (hasText(query.uiPermissionCode())) {
            String targetUiCode = query.uiPermissionCode().trim();
            UiNodeSpec targetUi = findUiByCode(uiNodes, targetUiCode);
            if (targetUi == null) {
                uiCheckAllowed = false;
                uiFailureReason = "拒绝访问：目标系统「" + snapshot.systemCode() + "」不存在 UI 权限短码「" + targetUiCode + "」";
            } else if ("DIRECTORY".equals(targetUi.type())) {
                uiCheckAllowed = false;
                uiFailureReason = "拒绝访问：UI 节点「" + targetUiCode + "」为目录（DIRECTORY），仅作结构分组不可作为生效权限";
            } else if (!effectiveUiIds.contains(targetUi.id())) {
                uiCheckAllowed = false;
                String prunedCause = diagnoseSingleUiNodePruneReason(targetUi, rawGrantedUiIds, uiNodes);
                uiFailureReason = prunedCause != null
                        ? "拒绝访问：" + prunedCause
                        : "拒绝访问：当前有效角色闭包未获授 UI 权限「" + targetUiCode + "」";
            }
        }

        boolean apiCheckAllowed = true;
        String apiFailureReason = null;
        String apiPassDetail = null;
        if (hasText(query.apiOperationId()) || hasText(query.httpMethod())) {
            SimulationApiRouteSpec route = resolveTargetApiRoute(snapshot.apiRoutes(), query);
            if (route == null) {
                apiCheckAllowed = false;
                String targetDesc = hasText(query.apiOperationId())
                        ? "operationId=" + query.apiOperationId().trim()
                        : query.httpMethod().trim().toUpperCase() + " " + normalizePath(query.requestPath());
                apiFailureReason = "拒绝访问：目标接口（" + targetDesc + "）未在系统受控 API 路由表中登记，按默认拒绝阻断";
            } else if (!route.enabled()) {
                apiCheckAllowed = false;
                apiFailureReason = "拒绝访问：受控 API「" + route.operationId() + "」当前已被停用";
            } else if ("PUBLIC".equals(route.accessPolicy()) || "AUTHENTICATED".equals(route.accessPolicy())) {
                apiPassDetail = "目标 API「" + route.operationId() + "」访问策略为 " + route.accessPolicy() + "，已认证会话可调用";
            } else {
                // PROTECTED：必须经 UI <-> API 映射至少命中一个有效 UI 节点
                if (route.mappedUiIds().isEmpty()) {
                    apiCheckAllowed = false;
                    apiFailureReason = "拒绝访问：受保护 API「" + route.operationId() + "」缺少任何 UI ↔ API 映射绑定";
                } else {
                    for (Long mappedUiId : route.mappedUiIds()) {
                        if (effectiveUiIds.contains(mappedUiId)) {
                            UiNodeSpec hitUi = uiNodes.get(mappedUiId);
                            String hitCode = hitUi != null ? hitUi.code() : String.valueOf(mappedUiId);
                            matchedMappings.add(hitCode + " -> " + route.operationId()
                                    + " (" + route.method() + " " + route.pathTemplate() + ")");
                        }
                    }
                    if (matchedMappings.isEmpty()) {
                        apiCheckAllowed = false;
                        String prunedReason = diagnoseMappedUiPruneReason(route.mappedUiIds(), rawGrantedUiIds, uiNodes);
                        if (prunedReason != null) {
                            apiFailureReason = "拒绝访问：受保护 API「" + route.operationId() + "」关联的 UI 权限因树状态失效 — " + prunedReason;
                        } else {
                            List<String> requiredUiCodes = route.mappedUiIds().stream()
                                    .map(uiNodes::get)
                                    .filter(Objects::nonNull)
                                    .map(UiNodeSpec::code)
                                    .toList();
                            apiFailureReason = "拒绝访问：当前有效角色未获授受保护 API「" + route.operationId()
                                    + "」映射关联的有效菜单或按钮 " + requiredUiCodes;
                        }
                    } else {
                        apiPassDetail = "经 UI ↔ API 映射命中 " + matchedMappings;
                    }
                }
            }
        }

        boolean finalAllowed = uiCheckAllowed && apiCheckAllowed;
        String finalReason;
        if (!finalAllowed) {
            finalReason = !uiCheckAllowed ? uiFailureReason : apiFailureReason;
            steps.add(new DomainDecisionStep("STAGE_5_TARGET_AND_API_MAPPING", "目标权限与 UI ↔ API 映射命中核验", false, finalReason));
        } else {
            List<String> passParts = new ArrayList<>();
            if (hasText(query.uiPermissionCode())) {
                passParts.add("有效 UI 权限「" + query.uiPermissionCode().trim() + "」核验通过");
            }
            if (apiPassDetail != null) {
                passParts.add(apiPassDetail);
            }
            finalReason = "鉴权通过：" + String.join("；", passParts);
            steps.add(new DomainDecisionStep("STAGE_5_TARGET_AND_API_MAPPING", "目标权限与 UI ↔ API 映射命中核验", true, finalReason));
        }

        return new SimulationDecisionReport(
                finalAllowed,
                finalReason,
                query.traceId(),
                snapshot.systemCode(),
                snapshot.systemStatus(),
                snapshot.userId(),
                snapshot.userSubject(),
                snapshot.userStatus(),
                true,
                activatableRoles,
                chosenDirectRoleIds,
                effectiveRoleCodes,
                inheritancePathsByRole,
                urViolationMsgs,
                rpViolationMsgs,
                true,
                effectiveUiCodes,
                matchedMappings,
                steps);
    }

    /**
     * 构造在中间阶段提前终止的不可变模拟鉴权报告。
     */
    private static SimulationDecisionReport buildStoppedReport(
            boolean allowed,
            String reason,
            SimulationTargetQuery query,
            AuthorizationSimulationInputSnapshot snapshot,
            List<DomainRoleItem> activatableRoles,
            List<Long> simulatedActiveRoleIds,
            List<String> effectiveRoleCodes,
            Map<String, List<List<String>>> inheritancePathsByRole,
            List<String> urViolations,
            List<String> rpViolations,
            boolean loginRootSatisfied,
            List<String> effectiveUiCodes,
            List<DomainDecisionStep> steps) {
        return new SimulationDecisionReport(
                allowed,
                reason,
                query.traceId(),
                snapshot.systemCode(),
                snapshot.systemStatus(),
                snapshot.userId(),
                snapshot.userSubject(),
                snapshot.userStatus(),
                true,
                activatableRoles,
                simulatedActiveRoleIds,
                effectiveRoleCodes,
                inheritancePathsByRole,
                urViolations,
                rpViolations,
                loginRootSatisfied,
                effectiveUiCodes,
                List.of(),
                steps);
    }

    /**
     * 汇总从全部模拟激活直接角色出发到达各有效角色的全部启用继承路径（以角色编码序列表示）。
     */
    private static Map<String, List<List<String>>> buildInheritancePathsByRoleCode(
            List<Long> activeDirectRoleIds,
            Set<Long> enabledRoleIds,
            Map<Long, Set<Long>> adj,
            Map<Long, SimulationRoleMeta> rolesById) {
        Map<String, List<List<String>>> result = new LinkedHashMap<>();
        for (Long startId : activeDirectRoleIds) {
            Map<Long, List<List<Long>>> byTarget = RbacDerivationAlgorithms.enumerateAllEnabledPaths(
                    startId, enabledRoleIds, adj);
            for (Map.Entry<Long, List<List<Long>>> entry : byTarget.entrySet()) {
                SimulationRoleMeta targetMeta = rolesById.get(entry.getKey());
                if (targetMeta == null) {
                    continue;
                }
                List<List<String>> list = result.computeIfAbsent(targetMeta.code(), k -> new ArrayList<>());
                for (List<Long> idPath : entry.getValue()) {
                    List<String> codePath = idPath.stream()
                            .map(rolesById::get)
                            .filter(Objects::nonNull)
                            .map(SimulationRoleMeta::code)
                            .toList();
                    if (!list.contains(codePath)) {
                        list.add(codePath);
                    }
                }
            }
        }
        return result.entrySet().stream()
                .collect(Collectors.toMap(
                        Map.Entry::getKey,
                        e -> List.copyOf(e.getValue()),
                        (a, b) -> a,
                        LinkedHashMap::new));
    }

    /**
     * 计算目标系统内每个启用角色各自的有效 UI 资源集合（供角色-权限约束规则核验）。
     */
    private static Map<Long, Set<Long>> computePerRoleEffectiveUiMap(
            Set<Long> enabledRoleIds,
            Map<Long, Set<Long>> adj,
            Map<Long, UiNodeSpec> uiNodes,
            Map<Long, Set<Long>> directGrantsByRole) {
        Map<Long, Set<Long>> map = new HashMap<>();
        for (Long roleId : enabledRoleIds) {
            Set<Long> closure = RbacDerivationAlgorithms.computeEnabledClosure(List.of(roleId), enabledRoleIds, adj);
            Set<Long> raw = new LinkedHashSet<>();
            for (Long r : closure) {
                raw.addAll(directGrantsByRole.getOrDefault(r, Set.of()));
            }
            map.put(roleId, RbacDerivationAlgorithms.computeEffectiveUiIds(raw, uiNodes));
        }
        return map;
    }

    /**
     * 判断角色-权限约束规则是否适用于当前模拟有效角色集合（无特定 {@code targetRoleId} 的系统级规则或命中闭包角色时适用）。
     */
    private static boolean filterMatchesClosureRoles(Long ruleTargetRoleId, Set<Long> closureRoleIds) {
        return ruleTargetRoleId == null || closureRoleIds.contains(ruleTargetRoleId);
    }

    /**
     * 在系统 UI 树字典中查找顶层 {@code LOGIN} 根菜单节点。
     */
    private static UiNodeSpec findTopLevelLoginMenu(Map<Long, UiNodeSpec> uiNodes) {
        for (UiNodeSpec n : uiNodes.values()) {
            if (n.parentId() == null && "LOGIN".equals(n.code()) && "MENU".equals(n.type())) {
                return n;
            }
        }
        return null;
    }

    /**
     * 按短码在系统 UI 树字典中查找对应节点。
     */
    private static UiNodeSpec findUiByCode(Map<Long, UiNodeSpec> uiNodes, String code) {
        for (UiNodeSpec n : uiNodes.values()) {
            if (code.equals(n.code())) {
                return n;
            }
        }
        return null;
    }

    /**
     * 诊断单个目标 UI 节点虽可能已获直接授权、或因自身/祖先 {@code DIRECTORY} 与 {@code MENU} 停用或缺失授权而被裁剪的精确原因。
     */
    private static String diagnoseSingleUiNodePruneReason(
            UiNodeSpec leaf,
            Set<Long> rawGrantedUiIds,
            Map<Long, UiNodeSpec> uiNodes) {
        if (!leaf.isEnabled()) {
            return "UI 资源「" + leaf.code() + "」自身处于停用状态";
        }
        Set<Long> visited = new HashSet<>();
        UiNodeSpec cursor = leaf.parentId() == null ? null : uiNodes.get(leaf.parentId());
        while (cursor != null && visited.add(cursor.id())) {
            if (!cursor.isEnabled()) {
                if ("DIRECTORY".equals(cursor.type())) {
                    return "祖先目录「" + cursor.code() + "」已停用，级联截断下属菜单与按钮权限";
                }
                return "祖先菜单「" + cursor.code() + "」已停用，截断下属权限";
            }
            if ("MENU".equals(cursor.type()) && rawGrantedUiIds.contains(leaf.id()) && !rawGrantedUiIds.contains(cursor.id())) {
                return "已获授「" + leaf.code() + "」，但缺少祖先菜单「" + cursor.code() + "」授权导致不生效";
            }
            cursor = cursor.parentId() == null ? null : uiNodes.get(cursor.parentId());
        }
        return null;
    }

    /**
     * 诊断受保护 API 映射关联的候选 UI 节点集合因祖先目录停用或祖先菜单未授权而被截断的精确原因。
     */
    private static String diagnoseMappedUiPruneReason(
            Set<Long> mappedUiIds,
            Set<Long> rawGrantedUiIds,
            Map<Long, UiNodeSpec> uiNodes) {
        // 优先诊断当前角色已经获授、但因自身或祖先 DIRECTORY/MENU 停用而失效的映射节点
        for (Long uiId : mappedUiIds) {
            UiNodeSpec node = uiNodes.get(uiId);
            if (node != null && rawGrantedUiIds.contains(uiId)) {
                String cause = diagnoseSingleUiNodePruneReason(node, rawGrantedUiIds, uiNodes);
                if (cause != null) {
                    return cause;
                }
            }
        }
        // 其次检查映射关联的 UI 节点是否整体处于祖先 DIRECTORY 停用或自身停用态
        for (Long uiId : mappedUiIds) {
            UiNodeSpec node = uiNodes.get(uiId);
            if (node != null) {
                String cause = diagnoseSingleUiNodePruneReason(node, rawGrantedUiIds, uiNodes);
                if (cause != null) {
                    return cause;
                }
            }
        }
        return null;
    }

    /**
     * 按 {@code apiOperationId} 或归一化 {@code httpMethod + requestPath} 定位系统登记的受控 API 路由规约。
     */
    private static SimulationApiRouteSpec resolveTargetApiRoute(
            List<SimulationApiRouteSpec> apiRoutes,
            SimulationTargetQuery query) {
        if (hasText(query.apiOperationId())) {
            String targetOp = query.apiOperationId().trim();
            for (SimulationApiRouteSpec r : apiRoutes) {
                if (targetOp.equals(r.operationId())) {
                    return r;
                }
            }
            return null;
        }
        String method = query.httpMethod().trim();
        String normPath = normalizePath(query.requestPath());
        for (SimulationApiRouteSpec r : apiRoutes) {
            if (r.method().equalsIgnoreCase(method) && matchRouteTemplate(r.pathTemplate(), normPath)) {
                return r;
            }
        }
        return null;
    }

    /**
     * 纯 JDK 归一化请求路径（剥离查询串、合并多余斜杠并移除非根路径尾斜杠）。
     */
    private static String normalizePath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return "/";
        }
        String withoutQuery = rawPath.trim();
        int qIdx = withoutQuery.indexOf('?');
        if (qIdx >= 0) {
            withoutQuery = withoutQuery.substring(0, qIdx);
        }
        String clean = withoutQuery.replaceAll("/+", "/");
        if (clean.length() > 1 && clean.endsWith("/")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        return clean.isEmpty() ? "/" : clean;
    }

    /**
     * 纯 JDK Ant/REST 风格路径模板匹配器（支持 {@code {pathVar}}、{@code *} 单段通配与 {@code **} 多段通配，零 Spring 依赖）。
     */
    private static boolean matchRouteTemplate(String template, String normalizedPath) {
        String normTpl = normalizePath(template);
        String[] tplSegs = "/".equals(normTpl) ? new String[0] : normTpl.substring(1).split("/");
        String[] pathSegs = "/".equals(normalizedPath) ? new String[0] : normalizedPath.substring(1).split("/");
        return matchSegments(tplSegs, 0, pathSegs, 0);
    }

    /**
     * 递归匹配路径模板分段与请求路径分段。
     */
    private static boolean matchSegments(String[] tpl, int ti, String[] path, int pi) {
        while (ti < tpl.length && pi < path.length) {
            String t = tpl[ti];
            if ("**".equals(t)) {
                if (ti == tpl.length - 1) {
                    return true;
                }
                for (int nextPi = pi; nextPi <= path.length; nextPi++) {
                    if (matchSegments(tpl, ti + 1, path, nextPi)) {
                        return true;
                    }
                }
                return false;
            }
            if (!matchesSingleSegment(t, path[pi])) {
                return false;
            }
            ti++;
            pi++;
        }
        while (ti < tpl.length && "**".equals(tpl[ti])) {
            ti++;
        }
        return ti == tpl.length && pi == path.length;
    }

    /**
     * 判断单个路径分段是否匹配模板分段（支持字面量相等、{@code {var}} 占位符或 {@code *} 单段通配）。
     */
    private static boolean matchesSingleSegment(String tplSeg, String pathSeg) {
        if ("*".equals(tplSeg)) {
            return !pathSeg.isEmpty();
        }
        if (tplSeg.startsWith("{") && tplSeg.endsWith("}") && tplSeg.length() > 2) {
            return !pathSeg.isEmpty();
        }
        return tplSeg.equals(pathSeg);
    }

    /**
     * 判断字符串是否为非空白文本。
     */
    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }
}
