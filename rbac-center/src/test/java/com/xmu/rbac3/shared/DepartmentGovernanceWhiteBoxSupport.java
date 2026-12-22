package com.xmu.rbac3.shared;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.xmu.rbac3.service.governance.DepartmentUserGovernanceService;
import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort;
import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort.DepartmentRecord;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.shared.policy.OperatorPrivilegeCeilingPolicy;
import com.xmu.rbac3.service.shared.policy.StaticConstraintCompliancePolicy;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public abstract class DepartmentGovernanceWhiteBoxSupport {

    protected final DepartmentUserPersistencePort persistence = mock(DepartmentUserPersistencePort.class);
    protected final StaticConstraintCompliancePolicy compliance = mock(StaticConstraintCompliancePolicy.class);
    protected final MutationAuditRecorder audits = mock(MutationAuditRecorder.class);
    protected final DepartmentUserGovernanceService service;

    protected DepartmentGovernanceWhiteBoxSupport() {
        var operator = mock(CurrentOperatorProvider.class);
        when(operator.requireCurrentOperator()).thenReturn(new OperatorContext(
                1L, "fixture-admin", "fixture-admin", "Fixture Admin", 1L, "/1/", 1L, "rbac-center",
                0L, 0L, true, Set.of(), Set.of(), List.of(), Map.of()));
        service = new DepartmentUserGovernanceService(persistence, mock(PasswordCryptoPort.class),
                mock(OperatorPrivilegeCeilingPolicy.class), compliance, operator, audits);
    }

    protected DepartmentRecord department(long id, Long parent, String path, String state, long version) {
        var record = new DepartmentRecord(id, parent, "QA_" + id, "QA " + id, path, state, version);
        when(persistence.findDepartmentById(id)).thenReturn(Optional.of(record));
        return record;
    }
}
