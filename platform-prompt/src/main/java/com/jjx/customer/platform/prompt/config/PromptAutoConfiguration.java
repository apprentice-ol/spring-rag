package com.jjx.customer.platform.prompt.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jjx.customer.platform.config.prompt.PromptStore;
import com.jjx.customer.platform.prompt.mapper.PromptBindingMapper;
import com.jjx.customer.platform.prompt.mapper.PromptBundleMapper;
import com.jjx.customer.platform.prompt.mapper.PromptBundleReleaseMapper;
import com.jjx.customer.platform.prompt.mapper.PromptMapper;
import com.jjx.customer.platform.prompt.mapper.PromptVersionMapper;
import com.jjx.customer.platform.prompt.service.PromptBindingService;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

import java.util.Map;

/**
 * 纯脚手架模式（无 platform-business）下的默认 PromptBindingService 兜底装配。
 * 业务模块存在时由其 @Configuration 提前注册带 AgentCatalog 必需 key 清单的 Bean，此处自动让位。
 */
@AutoConfiguration
public class PromptAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(PromptBindingService.class)
    public PromptBindingService promptBindingService(
            PromptBindingMapper bindingMapper,
            PromptBundleMapper bundleMapper,
            PromptBundleReleaseMapper releaseMapper,
            PromptMapper promptMapper,
            PromptVersionMapper versionMapper,
            PromptStore promptStore,
            ObjectMapper objectMapper) {
        return new PromptBindingService(
                bindingMapper,
                bundleMapper,
                releaseMapper,
                promptMapper,
                versionMapper,
                promptStore,
                objectMapper,
                Map.of());
    }
}
