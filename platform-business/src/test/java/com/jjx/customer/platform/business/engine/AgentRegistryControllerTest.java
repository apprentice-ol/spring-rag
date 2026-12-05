package com.jjx.customer.platform.business.engine;

import com.jjx.customer.platform.business.ops.OpsDiagnosisStages;
import com.jjx.customer.platform.config.properties.AgentProperties;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * /agent/registry 能力清单投影的守护测试：可选工具（oo_* OpenObserve MCP 工具）作为
 * {@code optionalTools} 单独展示，必需工具清单（{@code tools}）与
 * {@code OpsDiagnosisStages.Stage.toolIds()} 的语义都不能被它污染。
 */
class AgentRegistryControllerTest {

    private final AgentRegistryController controller = new AgentRegistryController(new AgentProperties());

    @Test
    void investigate阶段的必需与可选工具分开展示() {
        AgentRegistryController.StageView investigate = stageByName(
                AgentCatalog.OPS.id(), "investigate");

        assertEquals(3, investigate.tools().size(),
                "investigate 的 tools 应只含 3 个必需工具（无多余项）");
        assertEquals(Set.copyOf(List.of("get_time", "query_logs", "retrieve_knowledge")),
                Set.copyOf(investigate.tools()),
                "investigate 的 tools 应恰为 3 个必需工具（toolIds 是 Set 顺序不固定，仅比内容）");
        assertTrue(investigate.tools().stream().noneMatch(t -> t.startsWith("oo_")),
                "investigate 的 tools 不得混入可选工具");
        assertEquals(List.copyOf(OpsDiagnosisStages.INVESTIGATE.optionalTools()),
                investigate.optionalTools(),
                "investigate 的 optionalTools 应完整呈现图常量里的 5 个 oo_* 工具");
        assertThrows(UnsupportedOperationException.class,
                () -> investigate.optionalTools().add("x"),
                "optionalTools 应不可变");
    }

    @Test
    void resolve与verify阶段没有可选工具() {
        assertEquals(List.of(), stageByName(AgentCatalog.OPS.id(), "resolve").optionalTools());
        assertEquals(List.of(), stageByName(AgentCatalog.OPS.id(), "verify").optionalTools());
    }

    @Test
    void opsAgent视图汇总可选工具且必需工具清单不含可选() {
        AgentRegistryController.AgentView ops = agentById(AgentCatalog.OPS.id());

        assertTrue(ops.tools().stream().noneMatch(t -> t.startsWith("oo_")),
                "AgentView.tools 仍应只含必需工具");
        assertEquals(List.copyOf(OpsDiagnosisStages.INVESTIGATE.optionalTools()),
                ops.optionalTools(),
                "AgentView.optionalTools 应汇总各阶段的 5 个 oo_* 工具（去重后）");
    }

    @Test
    void toolIds语义未变仍只含必需工具() {
        assertEquals(Set.copyOf(List.of("get_time", "query_logs", "retrieve_knowledge")),
                OpsDiagnosisStages.INVESTIGATE.toolIds(),
                "toolIds() 语义不得改变：仍然只有 3 个必需工具");
    }

    @Test
    void knowledge与react_loop阶段均无可选工具() {
        assertEquals(List.of(), stageByName(AgentCatalog.KNOWLEDGE.id(), "retrieve").optionalTools());
        assertEquals(List.of(), stageByName(AgentCatalog.REACT.id(), "tool_loop").optionalTools());
    }

    private AgentRegistryController.AgentView agentById(String id) {
        return controller.registry().agents().stream()
                .filter(a -> a.type().equals(id))
                .findFirst()
                .orElseThrow(() -> new AssertionError("registry 里找不到 agent: " + id));
    }

    private AgentRegistryController.StageView stageByName(String agentId, String stageName) {
        return agentById(agentId).stageDetails().stream()
                .filter(s -> s.name().equals(stageName))
                .findFirst()
                .orElseThrow(() -> new AssertionError("agent " + agentId + " 找不到阶段: " + stageName));
    }
}
