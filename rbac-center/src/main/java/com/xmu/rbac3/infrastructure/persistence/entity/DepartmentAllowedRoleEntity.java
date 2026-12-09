package com.xmu.rbac3.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** 对应 {@code sys_department_allowed_role} 表。 */
@Entity
@Table(name = "sys_department_allowed_role")
public class DepartmentAllowedRoleEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "department_id", nullable = false)
    private long departmentId;

    @Column(name = "role_id", nullable = false)
    private long roleId;

    /** 读取持久化属性 {@code id}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public Long getId() { return id; }
    /** 设置持久化属性 {@code id}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setId(Long id) { this.id = id; }
    /** 读取持久化属性 {@code departmentId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public long getDepartmentId() { return departmentId; }
    /** 设置持久化属性 {@code departmentId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setDepartmentId(long departmentId) { this.departmentId = departmentId; }
    /** 读取持久化属性 {@code roleId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public long getRoleId() { return roleId; }
    /** 设置持久化属性 {@code roleId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setRoleId(long roleId) { this.roleId = roleId; }
}
