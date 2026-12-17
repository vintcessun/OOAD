package com.xmu.rbac3.api.governance;

import com.xmu.rbac3.api.common.AdminEnvelope;
import com.xmu.rbac3.service.port.governance.SessionProfileUseCase;
import com.xmu.rbac3.service.port.governance.SessionProfileUseCase.CurrentSessionProfileResult;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 权限中心管理端当前会话个人档案与导航菜单树 HTTP 入口控制器（单一职责聚焦 {@code GET /api/v1/session/profile}）。
 */
@RestController
@RequestMapping("/api/v1")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class SessionProfileController {

    private final SessionProfileUseCase sessionProfileUseCase;

    /**
     * 装配当前会话个人档案与导航权限入站用例契约。
     *
     * <p>职责：接收管理端会话外壳刷新请求并封装 {@link AdminEnvelope} 响应信封。
     * <p>GRASP：控制器（Controller）与低耦合（Low Coupling）。仅依赖接口隔离后的单一会话档案契约。
     *
     * @param sessionProfileUseCase 会话个人档案用例契约
     */
    public SessionProfileController(SessionProfileUseCase sessionProfileUseCase) {
        this.sessionProfileUseCase = sessionProfileUseCase;
    }

    /**
     * 读取当前已登录管理端用户的会话个人档案、可激活直接角色、只读继承角色与导航树快照。
     *
     * <p>GRASP：控制器（Controller）。
     *
     * @return 标准管理端响应信封
     */
    @GetMapping("/session/profile")
    public AdminEnvelope<CurrentSessionProfileResult> getSessionProfile() {
        return AdminEnvelope.of(sessionProfileUseCase.getCurrentSessionProfile());
    }
}
