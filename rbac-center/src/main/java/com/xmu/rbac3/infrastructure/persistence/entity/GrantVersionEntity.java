package com.xmu.rbac3.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** 对应 {@code sys_grant_version} 表（固定 id=1，仅全局图与超管缩权协调使用）。 */
@Entity
@Table(name = "sys_grant_version")
public class GrantVersionEntity {
    @Id
    private Short id;

    @Column(nullable = false)
    private long version;

    /** 供 JPA 反射实例化 {@code GrantVersionEntity} 使用的无参构造器（持久化框架契约，未单独引入 GRASP 原则）。 */
    public GrantVersionEntity() {}

    /** 使用给定主键或关联列字段构造 {@code GrantVersionEntity} 持久化实例（实体便捷构造器，未单独引入 GRASP 原则）。 */
    public GrantVersionEntity(Short id, long version) {
        this.id = id;
        this.version = version;
    }

    /** 读取持久化属性 {@code id}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public Short getId() { return id; }
    /** 设置持久化属性 {@code id}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setId(Short id) { this.id = id; }
    /** 读取持久化属性 {@code version}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public long getVersion() { return version; }
    /** 设置持久化属性 {@code version}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setVersion(long version) { this.version = version; }
}
