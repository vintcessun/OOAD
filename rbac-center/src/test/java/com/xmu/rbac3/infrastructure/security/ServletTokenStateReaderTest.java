package com.xmu.rbac3.infrastructure.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.xmu.rbac3.infrastructure.persistence.adapter.shared.HmacIntegrityPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.ServletTokenStateReader;
import com.xmu.rbac3.infrastructure.persistence.entity.DepartmentEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.TokenRevocationJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import java.util.Collections;
import org.junit.jupiter.api.Test;

/** 合并读取仍须实时检查撤销、HMAC、令牌世代、账号活动态与部门存在性。 */
class ServletTokenStateReaderTest {
    /** 撤销令牌先拒绝，不加载用户或尝试命中授权缓存。 */
    @Test
    void revokedTokenFailsBeforeUserRead() {
        var revocations = mock(TokenRevocationJpaRepository.class);
        var users = mock(UserJpaRepository.class);
        var hmac = mock(HmacIntegrityPersistenceSupport.class);
        when(revocations.existsByJti("jti")).thenReturn(true);
        var reader = new ServletTokenStateReader(revocations, users, hmac);
        assertThatThrownBy(() -> reader.readVerifiedTokenState("jti", "subject", 0L))
                .isInstanceOfSatisfying(BusinessException.class, ex -> assertThat(ex.errorCode()).isEqualTo(BusinessErrorCode.TOKEN_REVOKED));
        verifyNoInteractions(users, hmac);
    }

    /** 用户行遭篡改时仍经过原有 HMAC 组件并失败关闭，不能仅凭版本号与缓存放行。 */
    @Test
    void tamperedUserFailsClosed() {
        var revocations = mock(TokenRevocationJpaRepository.class);
        var users = mock(UserJpaRepository.class);
        var hmac = mock(HmacIntegrityPersistenceSupport.class);
        var user = new UserEntity();
        when(users.findTokenUserAndDepartment("subject")).thenReturn(Collections.singletonList(new Object[]{user, null}));
        doThrow(new BusinessException(BusinessErrorCode.DATA_INTEGRITY_UNAVAILABLE, "tampered")).when(hmac).verifyUserIntegrity(user);
        var reader = new ServletTokenStateReader(revocations, users, hmac);
        assertThatThrownBy(() -> reader.readVerifiedTokenState("jti", "subject", 0L))
                .isInstanceOfSatisfying(BusinessException.class, ex -> assertThat(ex.errorCode()).isEqualTo(BusinessErrorCode.DATA_INTEGRITY_UNAVAILABLE));
    }

    /** 正常联查返回原验签行；同一读取器遇到新令牌世代、停用账号或缺失部门均拒绝。 */
    @Test
    void joinedReadPreservesTokenAccountAndDepartmentChecks() {
        var revocations = mock(TokenRevocationJpaRepository.class);
        var users = mock(UserJpaRepository.class);
        var hmac = mock(HmacIntegrityPersistenceSupport.class);
        var user = new UserEntity();
        user.setStatus("ACTIVE");
        var department = new DepartmentEntity();
        when(users.findTokenUserAndDepartment("subject")).thenReturn(Collections.singletonList(new Object[]{user, department}));
        var reader = new ServletTokenStateReader(revocations, users, hmac);
        assertThat(reader.readVerifiedTokenState("jti", "subject", 0L)).isEqualTo(new ServletTokenStateReader.VerifiedTokenState(user, department));
        verify(hmac).verifyUserIntegrity(user);
        user.setTokenVersion(1L);
        assertThatThrownBy(() -> reader.readVerifiedTokenState("jti", "subject", 0L))
                .isInstanceOfSatisfying(BusinessException.class, ex -> assertThat(ex.errorCode()).isEqualTo(BusinessErrorCode.TOKEN_REVOKED));
        user.setStatus("DISABLED");
        assertThatThrownBy(() -> reader.readVerifiedTokenState("jti", "subject", 1L))
                .isInstanceOfSatisfying(BusinessException.class, ex -> assertThat(ex.errorCode()).isEqualTo(BusinessErrorCode.UNAUTHENTICATED));
        user.setStatus("ACTIVE");
        when(users.findTokenUserAndDepartment("subject")).thenReturn(Collections.singletonList(new Object[]{user, null}));
        assertThatThrownBy(() -> reader.readVerifiedTokenState("jti", "subject", 1L))
                .isInstanceOfSatisfying(BusinessException.class, ex -> assertThat(ex.errorCode()).isEqualTo(BusinessErrorCode.DEPARTMENT_NOT_FOUND));
    }
}
