package com.jjx.customer.platform.delivery.rest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jjx.customer.platform.business.ops.OpsRunner;
import com.jjx.customer.platform.business.trace.AgentTraceService;
import com.jjx.customer.platform.common.exception.ResourceNotFoundException;
import com.jjx.customer.platform.delivery.message.ConversationAccessService;
import com.jjx.customer.platform.delivery.message.mapper.ConversationMapper;
import com.jjx.customer.platform.delivery.message.mapper.MessageMapper;
import com.jjx.customer.platform.delivery.runtime.ActiveStreamRegistry;
import com.jjx.customer.platform.delivery.service.ChatService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * /chat/stream 越权守卫单测（Mockito mock 协作者 + MockHttpServletResponse，直调 stream）：
 * 归属校验抛 ResourceNotFoundException 时直写 404 JSON 并返回 null——本接口
 * produces=text/event-stream，@RestControllerAdvice 的 ResponseEntity&lt;Map&gt; 写 JSON
 * 会内容协商失败变 500，所以守卫必须在控制器内完成。
 */
class ChatControllerStreamGuardTest {

    /** 消息带双引号与反斜杠，验证响应体是 JSON 序列化而非字符串拼接（转义错了 roundtrip 就对不上） */
    private static final String DENY_MESSAGE = "会话不存在: \"conv-他人\"（含\\反斜杠）";

    @Test
    void 越权抛404_直写响应体并返回null_不进ChatService() throws Exception {
        ChatService chatService = mock(ChatService.class);
        ConversationAccessService accessService = mock(ConversationAccessService.class);
        doThrow(new ResourceNotFoundException(DENY_MESSAGE))
                .when(accessService).requireStreamWritable("conv-他人");
        ChatController controller = new ChatController(chatService, mock(ConversationMapper.class),
                mock(MessageMapper.class), mock(AgentTraceService.class), mock(ActiveStreamRegistry.class),
                mock(OpsRunner.class), accessService, new ObjectMapper());
        MockHttpServletResponse response = new MockHttpServletResponse();

        SseEmitter emitter = controller.stream("问题", "conv-他人", null, null, null, response);

        assertNull(emitter, "响应已提交，返回 null 让 Spring 不再做返回值处理");
        assertEquals(404, response.getStatus());
        // setCharacterEncoding 后 mock 容器会把 charset 拼进 Content-Type，分开断言类型与编码
        assertTrue(response.getContentType().startsWith("application/json"));
        assertEquals("UTF-8", response.getCharacterEncoding());
        JsonNode body = new ObjectMapper().readTree(response.getContentAsString());
        assertEquals(404, body.get("code").asInt());
        assertEquals(DENY_MESSAGE, body.get("message").asText());
        verifyNoInteractions(chatService);
    }
}
