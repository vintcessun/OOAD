package com.xmu.rbac3.infrastructure.persistence.adapter.shared;

import java.util.Objects;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 数据库事务提交后（{@code afterCommit}）的 Spring Cache 精确淘汰辅助组件。
 *
 * <p>设计整改说明（消除审查项 C02）：彻底拆分为单键精确淘汰 {@link #evictCacheEntryAfterCommit} 与分区显式清空
 * {@link #clearCacheAfterCommit} 两个语义单一的方法，严禁使用 {@code key == null} 作为暗含全区清空的控制耦合开关。
 */
@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class AfterCommitCacheEvictionSupport {

    private final CacheManager cacheManager;

    /**
     * 装配 Spring {@link CacheManager}。
     *
     * <p>职责：持有统一缓存管理器，供事务提交回调安全淘汰已失效缓存项。
     * <p>GRASP：纯虚构（Pure Fabrication）。缓存生命周期同步属于横切技术基础设施，独立封装以保持持久化与业务类的职责单一。
     *
     * @param cacheManager Spring 缓存管理器
     */
    public AfterCommitCacheEvictionSupport(CacheManager cacheManager) {
        this.cacheManager = cacheManager;
    }

    /**
     * 在当前数据库事务成功提交后精确淘汰指定缓存分区中的单个缓存键。
     *
     * <p>职责：确保数据库回滚时不误删缓存、提交成功后立即淘汰指定键（禁止传入 {@code null} 键）。
     * <p>GRASP：高内聚（High Cohesion）与低耦合（Low Coupling）。方法只做“按确定键单条淘汰”一件事，消除空值触发全区清理的控制耦合。
     *
     * @param cacheName 目标缓存分区名称（不可为空）
     * @param key       待淘汰的明确缓存键（不可为 {@code null}）
     */
    public void evictCacheEntryAfterCommit(String cacheName, Object key) {
        Objects.requireNonNull(cacheName, "cacheName must not be null");
        Objects.requireNonNull(key, "cache key must not be null; use clearCacheAfterCommit for region clear");
        runAfterCommitOrNow(() -> {
            Cache cache = cacheManager.getCache(cacheName);
            if (cache != null) {
                cache.evict(key);
            }
        });
    }

    /**
     * 在当前数据库事务成功提交后显式清空指定缓存分区的全部条目。
     *
     * <p>职责：仅在系统元数据或跨节点目录结构发生整体变更时，按明确语义清空对应命名缓存区。
     * <p>GRASP：高内聚（High Cohesion）。将“整区清空”表达为独立动宾方法，使调用方意图一目了然。
     *
     * @param cacheName 目标缓存分区名称（不可为空）
     */
    public void clearCacheAfterCommit(String cacheName) {
        Objects.requireNonNull(cacheName, "cacheName must not be null");
        runAfterCommitOrNow(() -> {
            Cache cache = cacheManager.getCache(cacheName);
            if (cache != null) {
                cache.clear();
            }
        });
    }

    /**
     * 若当前线程处于活跃 Spring 事务同步上下文，则注册到 {@code afterCommit} 执行；否则立即执行。
     *
     * <p>职责：统一封装事务同步钩子注册判断，防止在事务未提交前提前暴露或清理缓存导致并发脏读回填。
     * <p>GRASP：保护变化（Protected Variations）。屏蔽事务同步激活与否的底层判断细节。
     *
     * @param action 待在事务提交后执行的缓存动作
     */
    private void runAfterCommitOrNow(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }
}
