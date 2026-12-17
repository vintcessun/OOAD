package com.xmu.rbac3.service.port.governance;

import java.util.List;

/**
 * 管理端各治理用例端口（系统资源、部门用户、角色约束）之间复用的纯 JDK 只读值对象契约集合。
 *
 * <p>位于 {@code service.port.governance}，100% 纯记录类型，零框架与传输层状态码耦合。
 */
public final class GovernanceCommonModels {

    /**
     * 私有构造器，禁止实例化纯契约分组容器。
     *
     * <p>职责：封闭契约值对象分组类的实例化入口。
     * <p>GRASP：低耦合（Low Coupling）。抽取跨治理子域共用的值对象，消除子域用例接口之间的交叉反向引用。
     */
    private GovernanceCommonModels() {
    }

    /**
     * 角色简要引用项。
     */
    public record SimpleRoleRef(long id, String code, String name, String status) {
    }

    /**
     * 关联在 UI 权限节点上的后端 API 摘要项。
     */
    public record BoundApiSummaryItem(
            long id,
            String operationId,
            String method,
            String pathTemplate,
            String accessPolicy,
            boolean enabled
    ) {
    }

    /**
     * 单条继承路径及其有效/断路状态说明。
     */
    public record ProvenancePathItem(
            List<String> roleCodes,
            boolean effective,
            String brokenReasonZh
    ) {
    }

    /**
     * 角色或用户在单系统下的单个界面节点扩展溯源与关联 API 详情。
     */
    public record NodeProvenanceDetailItem(
            long uiResourceId,
            Long parentId,
            String type,
            String code,
            String labelZh,
            String status,
            boolean ancestorDisabled,
            boolean directlyGranted,
            boolean effectivelyGranted,
            List<ProvenancePathItem> paths,
            List<BoundApiSummaryItem> boundApis
    ) {
    }
}
