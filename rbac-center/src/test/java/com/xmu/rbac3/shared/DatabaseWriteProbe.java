package com.xmu.rbac3.shared;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;

/** Coordinates test threads at a repository write while leaving the SQL and transaction intact. */
@Aspect
public class DatabaseWriteProbe {

    @FunctionalInterface
    public interface BeforeFlush {
        void observe(Object entity) throws Exception;
    }

    private volatile BeforeFlush observer;

    public void beforeFlush(BeforeFlush observer) {
        this.observer = observer;
    }

    public void reset() {
        observer = null;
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
