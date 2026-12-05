package com.jjx.customer.platform.knowledge.rerank;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.google.gson.Gson;
import com.jjx.ai.llmobservability.observation.TelemetryTemplate;
import com.jjx.customer.platform.knowledge.retrieval.RetrievedChunk;
import com.jjx.customer.platform.knowledge.retrieval.SearchChannelType;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 百炼 Rerank 客户端单测（共享 OkHttpClient + Interceptor 回放预制响应）：
 * 响应顶层 usage 的解析（OpenAI 形态与百炼真实 total_tokens 形态）与降级批按 0 /
 * 跨批求和只记一次 / 缺 usage 不记 / HTTP 失败降级不记。
 */
class BaiLianRerankClientTest {

    private static final MediaType JSON = MediaType.parse("application/json");

    /** 用 Interceptor 造一个永不落网的客户端：所有请求回放同一 body/status。 */
    private BaiLianRerankClient client(String respBody, int status, TelemetryTemplate obsTemplate, int batchSize) {
        OkHttpClient http = new OkHttpClient.Builder()
                .addInterceptor(chain -> new Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(status)
                        .message("stub")
                        .body(ResponseBody.create(JSON, respBody))
                        .build())
                .build();
        BaiLianRerankClient client = new BaiLianRerankClient(http, new Gson(), obsTemplate);
        // 占位配置：单元测试不落真实端点与密钥
        ReflectionTestUtils.setField(client, "baseUrl", "https://rerank.invalid/api/v1/services/rerank/text-rerank");
        ReflectionTestUtils.setField(client, "apiKey", "placeholder-api-key");
        ReflectionTestUtils.setField(client, "model", "qwen3-rerank");
        ReflectionTestUtils.setField(client, "minRelevanceScore", 0.0);
        ReflectionTestUtils.setField(client, "rerankTimeoutMs", 8000L);
        ReflectionTestUtils.setField(client, "batchSize", batchSize);
        client.initRerankEndpoint();
        return client;
    }

    private List<RetrievedChunk> candidates(int n) {
        List<RetrievedChunk> list = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            RetrievedChunk c = new RetrievedChunk("候选内容-" + i, 0.5,
                    Map.of("doc_id", "d-" + i), SearchChannelType.VECTOR);
            c.setOriginalScore(0.5);
            list.add(c);
        }
        return list;
    }

    @Test
    void 单批响应带usage_解析后记一次用量() {
        TelemetryTemplate obsTemplate = mock(TelemetryTemplate.class);
        String body = "{\"output\":{\"results\":[{\"index\":0,\"relevance_score\":0.9}]},"
                + "\"usage\":{\"prompt_tokens\":120,\"completion_tokens\":0}}";
        BaiLianRerankClient client = client(body, 200, obsTemplate, 12);

        List<RetrievedChunk> out = client.rerank("查询", candidates(2), 2);

        assertEquals(2, out.size(), "精排 1 条 + 下限关闭时补足 1 条");
        verify(obsTemplate).usage("qwen3-rerank", 120, 0);
    }

    @Test
    void 百炼真实响应usage只有total_tokens_全部算输入() {
        TelemetryTemplate obsTemplate = mock(TelemetryTemplate.class);
        // 2026-12 最小请求实测的真实响应形态：顶层 output / request_id / usage，
        // usage 只有 total_tokens（rerank 只按输入计费，output 恒 0）
        String body = "{\"output\":{\"results\":[{\"index\":0,\"relevance_score\":0.9}]},"
                + "\"request_id\":\"req-stub-0001\",\"usage\":{\"total_tokens\":99}}";
        BaiLianRerankClient client = client(body, 200, obsTemplate, 12);

        List<RetrievedChunk> out = client.rerank("查询", candidates(2), 2);

        assertEquals(2, out.size());
        verify(obsTemplate, times(1)).usage("qwen3-rerank", 99, 0);
    }

    @Test
    void 多批真实形态total_tokens跨批求和_只调用一次usage() {
        TelemetryTemplate obsTemplate = mock(TelemetryTemplate.class);
        // batchSize=2，5 个候选 → 3 批，真实响应形态每批 usage 只有 total_tokens=100 → 合计 300、输出 0
        String body = "{\"output\":{\"results\":[{\"index\":0,\"relevance_score\":0.9}]},"
                + "\"request_id\":\"req-stub-0002\",\"usage\":{\"total_tokens\":100}}";
        BaiLianRerankClient client = client(body, 200, obsTemplate, 2);

        List<RetrievedChunk> out = client.rerank("查询", candidates(5), 5);

        assertEquals(5, out.size());
        verify(obsTemplate, times(1)).usage("qwen3-rerank", 300, 0);
    }

    @Test
    void 响应缺usage_不调用usage() {
        TelemetryTemplate obsTemplate = mock(TelemetryTemplate.class);
        String body = "{\"output\":{\"results\":[{\"index\":0,\"relevance_score\":0.9}]}}";
        BaiLianRerankClient client = client(body, 200, obsTemplate, 12);

        client.rerank("查询", candidates(2), 2);

        verify(obsTemplate, never()).usage(anyString(), anyInt(), anyInt());
    }

    @Test
    void http失败走降级_不调用usage() {
        TelemetryTemplate obsTemplate = mock(TelemetryTemplate.class);
        BaiLianRerankClient client = client("{}", 500, obsTemplate, 12);

        List<RetrievedChunk> out = client.rerank("查询", candidates(2), 2);

        assertEquals(2, out.size(), "HTTP 失败降级为原序截断");
        verify(obsTemplate, never()).usage(anyString(), anyInt(), anyInt());
    }
}
