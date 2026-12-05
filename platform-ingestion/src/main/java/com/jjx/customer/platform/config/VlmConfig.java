package com.jjx.customer.platform.config;

import com.jjx.customer.platform.config.properties.VlmProperties;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * VLM 多模态 ChatClient 装配（百炼 qwen-vl）。
 * <p>仅入库域 {@link VlmClient} 使用，随 {@link VlmProperties} 一并留在 {@code platform-ingestion}。</p>
 */
@Configuration
public class VlmConfig {

    /**
     * VLM 多模态 ChatClient：百炼 qwen-vl（DeepSeek chat 不支持图片输入，图片描述必须独立模型）。
     * <p>无 Advisor，给 ImageChunker 图片描述用（入库时逐图调 VLM 生成 description，
     * 对齐 ragent ImageDocumentParser 的双文本策略：description 进 embeddingText 参与检索、
     * 原图 URL 留在 content 供展示）。模型参数见 {@code rag.vlm.*}。</p>
     */
    @Bean("vlmChatClient")
    public ChatClient vlmChatClient(VlmProperties props) {
        // Spring AI 1.1.x：OpenAiChatModel 通过 OpenAiApi 构造（builder().openAiApi(...)）
        OpenAiApi api = OpenAiApi.builder()
                .baseUrl(props.getBaseUrl())
                .apiKey(props.getApiKey())
                .build();
        OpenAiChatModel model = OpenAiChatModel.builder()
                .openAiApi(api)
                .defaultOptions(OpenAiChatOptions.builder()
                        .model(props.getModel())
                        .temperature(0.1)
                        .build())
                .build();
        return ChatClient.create(model);
    }
}
