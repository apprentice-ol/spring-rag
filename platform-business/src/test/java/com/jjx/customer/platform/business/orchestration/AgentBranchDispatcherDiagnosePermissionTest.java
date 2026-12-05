package com.jjx.customer.platform.business.orchestration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.jjx.customer.platform.business.ops.OpsRunner;
import com.jjx.customer.platform.business.ops.rest.DiagnoseController;
import com.jjx.customer.platform.common.auth.AuthPrincipal;
import com.jjx.customer.platform.common.auth.CurrentUserHolder;
import com.jjx.customer.platform.delivery.DeliveryPort;
import com.jjx.customer.platform.delivery.DeliveryPortFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.access.prepost.PreAuthorize;

import java.util.Set;

/**
 * 聊天里进运维诊断的权限守卫单测（2026-12-04 终审后补）：/chat/stream 只要求「发起对话」，
 * 诊断 agent 却会查全平台的日志与链路，所以分派器入口按 DiagnoseController 同一个权限点
 * ops:diagnose:run 判——没权限就回一条提示、不拿降级名额、不跑诊断。
 *
 * <p><b>为什么值得测</b>：对外 MCP 端点上的同类越权（oo_* 工具）是终审发现的，聊天这条路径当时没被发现，
 * 因为权限点只标在了 REST 控制器上。守卫一旦被挪到降级闸之后或被删掉，第一个用例会立刻变红。</p>
 */
class AgentBranchDispatcherDiagnosePermissionTest {

    private OpsRunner opsRunner;
    private DeliveryPortFactory<Object> factory;
    private DeliveryPort port;
    private DegradeGate<Object> degradeGate;
    private AgentBranchDispatcher<Object> dispatcher;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        opsRunner = mock(OpsRunner.class);
        factory = mock(DeliveryPortFactory.class);
        port = mock(DeliveryPort.class);
        degradeGate = mock(DegradeGate.class);
        dispatcher = new AgentBranchDispatcher<>(opsRunner, factory, degradeGate);
        when(factory.begin(any(), anyString(), anyString(), anyString(), anyString(), any())).thenReturn(port);
    }

    @AfterEach
    void tearDown() {
        CurrentUserHolder.clear();
    }

    @Test
    void 无诊断权限的用户只收到一条提示_不进诊断分支() {
        CurrentUserHolder.set(new AuthPrincipal("7", "u7", "u7", Set.of("VIEWER"),
                Set.of("chat:chat:send", "chat:conversation:create")));

        dispatcher.runAgentBranch("ops_diagnose", "最近有什么报错", "conv-1", new Object(), "trace-1",
                null, null, null);

        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(port).emitNotice(eq("conv-1"), text.capture(), eq("trace-1"));
        assertEquals(AgentBranchDispatcher.DIAGNOSE_DENIED_MESSAGE, text.getValue());
        // 没拿降级名额、没跑诊断，也没发「正在排查」的开场白
        verifyNoInteractions(opsRunner, degradeGate);
        verify(port, never()).emitDelta(anyString(), anyString());
    }

    @Test
    void 有诊断权限的用户照常进入诊断分支() {
        CurrentUserHolder.set(new AuthPrincipal("2", "u", "u", Set.of("USER"),
                Set.of("chat:chat:send", "ops:diagnose:run")));

        dispatcher.runAgentBranch("ops_diagnose", "最近有什么报错", "conv-1", new Object(), "trace-1",
                null, null, null);

        assertReachedDegradeGate();
    }

    @Test
    void 没有身份时不受限() {
        // 未装鉴权模块的部署：没有权限可判。免登态运行时过滤器会注入持有全部权限的 local-admin，不属于这一支。
        dispatcher.runAgentBranch("ops_diagnose", "最近有什么报错", "conv-1", new Object(), "trace-1",
                null, null, null);

        assertReachedDegradeGate();
    }

    /** 放行后应走到降级闸；闸门在单测里不放行（返回 null），所以这里的预期是「到达闸门」而不是跑完诊断 */
    private void assertReachedDegradeGate() {
        verify(degradeGate).tryAcquire(eq("conv-1"), any(), eq("trace-1"));
        verify(port, never()).emitNotice(anyString(), anyString(), anyString());
        // 分派器用的权限点必须和 DiagnoseController 类级注解是同一个码，两处各写各的迟早会漂移
        PreAuthorize controllerAnnotation = DiagnoseController.class.getAnnotation(PreAuthorize.class);
        assertTrue(controllerAnnotation.value().contains("'" + AgentBranchDispatcher.DIAGNOSE_PERMISSION + "'"),
                "DiagnoseController 的权限注解是 " + controllerAnnotation.value());
    }
}
