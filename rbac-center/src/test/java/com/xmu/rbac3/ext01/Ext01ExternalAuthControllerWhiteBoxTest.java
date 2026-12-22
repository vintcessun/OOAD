package com.xmu.rbac3.ext01;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xmu.rbac3.api.auth.ExternalAuthAndDirectoryController;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.ApiPermissionCheckResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.CurrentIdentityResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.LoginCommand;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.LoginTokenResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase;
import com.xmu.rbac3.service.port.log.AuditLogPort;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class Ext01ExternalAuthControllerWhiteBoxTest {

    private static final String COURSE = "course-project-management";
    private final IdentitySessionUseCase identity = mock(IdentitySessionUseCase.class);
    private final ExternalDirectoryUseCase directory = mock(ExternalDirectoryUseCase.class);
    private final AuditLogPort audit = mock(AuditLogPort.class);
    private final CurrentOperatorProvider operator = mock(CurrentOperatorProvider.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
            new ExternalAuthAndDirectoryController(identity, directory, audit, operator)).build();

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void mapsBothLoginFormsToTheUseCaseAndReturnsAFlatResponse(boolean useSystemsArray) throws Exception {
        var request = new HashMap<String, Object>(Map.of("username", "qa-teacher", "password", "fixture-password",
                "activeRoleIds", List.of(12L, 24L)));
        request.put(useSystemsArray ? "systems" : "systemCode", useSystemsArray ? List.of(COURSE) : COURSE);
        when(identity.login(any(LoginCommand.class))).thenReturn(new LoginTokenResult("fixture-token", "Bearer", 3600));

        mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(new ObjectMapper().writeValueAsBytes(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("fixture-token"))
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(3600))
                .andExpect(jsonPath("$.data").doesNotExist());

        verify(identity).login(new LoginCommand("qa-teacher", "fixture-password",
                useSystemsArray ? List.of(COURSE) : null, useSystemsArray ? null : COURSE, List.of(12L, 24L)));
        verifyNoInteractions(directory, audit, operator);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void delegatesTheExactOperationIdAndPreservesTheDecision(boolean allowed) throws Exception {
        String operationId = "review.ExportV2";
        when(identity.checkCurrentApiPermission(operationId)).thenReturn(new ApiPermissionCheckResult(operationId, allowed));

        mvc.perform(get("/auth/api-permissions/{operationId}", operationId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.operationId").value(operationId))
                .andExpect(jsonPath("$.allowed").value(allowed))
                .andExpect(jsonPath("$.data").doesNotExist());

        verify(identity).checkCurrentApiPermission(operationId);
    }

    @Test
    void exposesTheIdentityUseCaseResultAtTheTopLevel() throws Exception {
        when(identity.getCurrentIdentity()).thenReturn(new CurrentIdentityResult(
                "qa-subject", List.of("teacher"), List.of("COURSE_VIEW")));

        mvc.perform(get("/auth/me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subject").value("qa-subject"))
                .andExpect(jsonPath("$.roles[0]").value("teacher"))
                .andExpect(jsonPath("$.permissions[0]").value("COURSE_VIEW"))
                .andExpect(jsonPath("$.data").doesNotExist());
    }
}
