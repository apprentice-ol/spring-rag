package com.jjx.customer.platform.ingestion.controller;

import com.jjx.customer.platform.ingestion.domain.entity.IngestionPipelineEntity;
import com.jjx.customer.platform.ingestion.engine.NodeConfig;
import com.jjx.customer.platform.ingestion.engine.PipelineDefinition;
import com.jjx.customer.platform.ingestion.service.IngestionPipelineService;
import java.util.List;
import java.util.Map;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.security.access.prepost.PreAuthorize;

/** 流水线 CRUD + 查定义。 */
@RestController
@RequestMapping("/ingestion/pipelines")
@RequiredArgsConstructor
@PreAuthorize("hasAuthority('knowledge:pipeline:list')")
public class IngestionPipelineController {

    private final IngestionPipelineService pipelineService;

    @PostMapping
    @PreAuthorize("hasAuthority('knowledge:pipeline:create')")
    public Map<String, Object> create(@RequestBody CreatePipelineRequest req) {
        Long id = pipelineService.createPipeline(req.getName(), req.getDescription(), req.getNodes());
        return Map.of("id", id);
    }

    @GetMapping
    @PreAuthorize("hasAuthority('knowledge:pipeline:list')")
    public List<IngestionPipelineEntity> list() {
        return pipelineService.listPipelines();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('knowledge:pipeline:list')")
    public IngestionPipelineEntity get(@PathVariable Long id) {
        return pipelineService.getPipeline(id);
    }

    @GetMapping("/{id}/definition")
    @PreAuthorize("hasAuthority('knowledge:pipeline:list')")
    public PipelineDefinition getDefinition(@PathVariable Long id) {
        return pipelineService.getDefinition(String.valueOf(id));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('knowledge:pipeline:delete')")
    public Map<String, Object> delete(@PathVariable Long id) {
        pipelineService.deletePipeline(id);
        return Map.of("deleted", id);
    }

    @Data
    public static class CreatePipelineRequest {
        private String name;
        private String description;
        private List<NodeConfig> nodes;
    }
}
