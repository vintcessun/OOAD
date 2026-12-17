package com.xmu.rbac3.service.shared.constraint;

import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintDimension;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintKind;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import java.util.Locale;

/**
 * 跨三套后端范式与约束治理服务共用的 RBAC2 约束枚举强类型解析器（纯 JDK 实现，零框架耦合）。
 */
public final class ConstraintEnumParsers {

    /**
     * 私有构造器，禁止实例化纯静态解析工具类。
     *
     * <p>职责：封闭静态解析器实例化入口。
     * <p>GRASP：高内聚（High Cohesion）与保护变化（Protected Variations）。消除多范式服务重复解析约束维度与种类字符串的冗余代码。
     */
    private ConstraintEnumParsers() {
    }

    /**
     * 将外部输入的约束维度字符串解析为强类型 {@link ConstraintDimension}，空值或非法取值快速失败抛出 {@code INVALID_CONSTRAINT_DEFINITION}。
     *
     * <p>职责：在进入领域计算与加锁前执行零 I/O 约束维度合法性快检。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param rawDimension 原始约束维度字符串
     * @return 解析后的约束维度枚举
     */
    public static ConstraintDimension parseDimension(String rawDimension) {
        if (rawDimension == null || rawDimension.isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "约束维度不能为空");
        }
        try {
            return ConstraintDimension.valueOf(rawDimension.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "非法约束维度: " + rawDimension);
        }
    }

    /**
     * 将外部输入的约束种类字符串解析为强类型 {@link ConstraintKind}，空值或非法取值快速失败抛出 {@code INVALID_CONSTRAINT_DEFINITION}。
     *
     * <p>职责：在进入领域计算与加锁前执行零 I/O 约束种类合法性快检。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param rawKind 原始约束种类字符串
     * @return 解析后的约束种类枚举
     */
    public static ConstraintKind parseKind(String rawKind) {
        if (rawKind == null || rawKind.isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "约束种类不能为空");
        }
        try {
            return ConstraintKind.valueOf(rawKind.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "非法约束种类: " + rawKind);
        }
    }
}
