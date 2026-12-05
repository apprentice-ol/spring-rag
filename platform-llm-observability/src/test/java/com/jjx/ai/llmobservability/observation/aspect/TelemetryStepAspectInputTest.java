package com.jjx.ai.llmobservability.observation.aspect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 步骤输入的采集回归（2026-12-05）：入口 span {@code rag.chat} 的输入里带着一段 HttpServletResponse 的
 * 序列化报错——方法参数里的 Servlet 请求 / 响应、流、SSE 发射器不是业务数据，不该进步骤输入。
 */
@SuppressWarnings("unchecked")
class TelemetryStepAspectInputTest {

    /** 伪装的 Servlet 响应：模块不依赖 Servlet API，切面按包名识别，测试替身借 jakarta.servlet 包名。 */
    static final class FakeServletResponse implements jakarta.servlet.http.ServletResponseStub {
    }

    @Test
    void 业务参数照常按参数名摘要() {
        Map<String, Object> input = (Map<String, Object>) TelemetryStepAspect.stepInput(
                new Object[]{"开具电子蓝票的接口怎么调用？", null, 3}, new String[]{"question", "agent", "topK"});

        assertEquals("开具电子蓝票的接口怎么调用？", input.get("question"));
        assertTrue(input.containsKey("agent"), "值为 null 的业务参数照常保留");
        assertNull(input.get("agent"));
        assertEquals(3, input.get("topK"));
    }

    @Test
    void 基础设施参数不进步骤输入其余参数名不变() {
        Object[] args = {"问题", new FakeServletResponse(), new SseEmitter(), new ByteArrayInputStream(new byte[0]), 7L};
        String[] names = {"question", "response", "emitter", "body", "conversationId"};

        Map<String, Object> input = (Map<String, Object>) TelemetryStepAspect.stepInput(args, names);

        assertEquals(List.of("question", "conversationId"), new ArrayList<>(input.keySet()));
        assertEquals("问题", input.get("question"));
        assertEquals(7L, input.get("conversationId"));
    }

    @Test
    void 参数全是基础设施对象时输入为空() {
        assertNull(TelemetryStepAspect.stepInput(new Object[]{new StringWriter()}, new String[]{"out"}));
    }

    @Test
    void 拿不到参数名时按剩余位置取名() {
        Map<String, Object> input = (Map<String, Object>) TelemetryStepAspect.stepInput(
                new Object[]{new FakeServletResponse(), "x"}, null);

        assertEquals("x", input.get("arg0"));
    }
}
