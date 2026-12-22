package com.xmu.rbac3.shared;

import com.xmu.rbac3.infrastructure.persistence.entity.AuditLogEntity;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Before;

/** Coordinates test threads at a repository write while leaving the SQL and transaction intact. */
@Aspect
public class DatabaseWriteProbe {

    @FunctionalInterface
    public interface BeforeFlush {
        void observe(Object entity) throws Exception;
    }

    private volatile BeforeFlush observer;
    private volatile BeforeFlush auditObserver;

    public void beforeFlush(BeforeFlush observer) {
        this.observer = observer;
    }

    public void reset() {
        observer = null;
        auditObserver = null;
    }

    public void beforeAuditSave(BeforeFlush observer) {
        auditObserver = observer;
    }

    @Before("execution(* org.springframework.data.jpa.repository.JpaRepository+.save(..)) && args(entity)")
    public void observeAuditSave(Object entity) throws Exception {
        BeforeFlush current = auditObserver;
        if (current != null && entity instanceof AuditLogEntity) {
            current.observe(entity);
        }
    }

    @Around("execution(* org.springframework.data.jpa.repository.JpaRepository+.saveAndFlush(..))")
    public Object observeRealFlush(ProceedingJoinPoint write) throws Throwable {
        BeforeFlush current = observer;
        if (current != null) {
            current.observe(write.getArgs()[0]);
        }
        return write.proceed();
    }
}
