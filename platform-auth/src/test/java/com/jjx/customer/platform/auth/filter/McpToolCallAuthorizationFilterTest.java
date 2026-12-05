package com.jjx.customer.platform.auth.filter;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.FileCopyUtils;

/**
 * /mcp 工具级授权单测：普通用户（只有 observe:mcp:call）调七个 oo_* 诊断工具一律 403 且不进链；
 * 调 knowledge_* 工具与 tools/list 照常放行，放行时下游可以重复读到原始请求体；
 * 有 observe:dashboard:view 的身份放行；批量请求里混入 oo_* 调用整体被拒；
 * <b>读不懂的请求体一律 400 不进链</b>（非法 JSON、非法字节、未知字符集、尾随值、重复键、结构不合协议）；
 * <b>匿名或没有 observe:mcp:call 的请求不读请求体</b>，原请求进链、由路径规则拒绝；能进 /mcp 的请求最多读
 * {@link McpToolCallAuthorizationFilter#MAX_BODY_BYTES}，超过回 413；
 * GET、非 /mcp 路径不处理；API Key 服务身份只有显式打开开关后才带看板权限。
 */
class McpToolCallAuthorizationFilterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String CALL_AUTHORITY = "observe:mcp:call";
    private static final String DASHBOARD_AUTHORITY = McpToolCallAuthorizationFilter.OBSERVABILITY_TOOL_AUTHORITY;
    private static final int MAX_BODY_BYTES = McpToolCallAuthorizationFilter.MAX_BODY_BYTES;
    private static final String[] OBSERVABILITY_TOOLS = {
            "oo_query_logs_by_trace", "oo_search_logs", "oo_top_error_patterns", "oo_query_trace_spans",
            "oo_find_slow_traces", "oo_service_health_summary", "oo_llm_usage_summary"};

    /** 记录链是否执行、下游第一次读到的请求体与请求对象，以及包装请求能否再读一遍 */
    private static final class CapturingChain implements FilterChain {
        boolean invoked;
        ServletRequestRecord seen;

        @Override
        public void doFilter(ServletRequest request, ServletResponse response)
                throws IOException, ServletException {
            invoked = true;
            ServletInputStream first = request.getInputStream();
            boolean finishedBeforeRead = first.isFinished();
            byte[] body = first.readAllBytes();
            boolean finishedAfterRead = first.isFinished();
            byte[] secondRead = request.getInputStream().readAllBytes();
            seen = new ServletRequestRecord(request, body, secondRead, finishedBeforeRead, finishedAfterRead);
        }
    }

    /** 只记录是否进链、拿到的是哪个请求，不读请求体（给「不该读请求体」的用例用） */
    private static final class RecordingChain implements FilterChain {
        boolean invoked;
        ServletRequest request;

        @Override
        public void doFilter(ServletRequest servletRequest, ServletResponse servletResponse) {
            invoked = true;
            request = servletRequest;
        }
    }

    /** 一读就抛异常的输入流：过滤器若碰了请求体，测试会直接失败 */
    private static final class UnreadableInputStream extends ServletInputStream {

        @Override
        public int read() throws IOException {
            throw new IOException("请求体不允许被读");
        }

        @Override
        public int read(byte[] bytes, int off, int len) throws IOException {
            throw new IOException("请求体不允许被读");
        }

        @Override
        public boolean isFinished() {
            return false;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener listener) {
            // 同步读取，不使用异步监听
        }
    }

    private record ServletRequestRecord(ServletRequest request, byte[] body, byte[] secondRead,
                                        boolean finishedBeforeRead, boolean finishedAfterRead) {
    }

    private final McpToolCallAuthorizationFilter filter = new McpToolCallAuthorizationFilter();

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private void loginWith(String... authorities) {
        List<SimpleGrantedAuthority> granted = new ArrayList<>();
        for (String authority : authorities) {
            granted.add(new SimpleGrantedAuthority(authority));
        }
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("tester", null, granted));
    }

    private MockHttpServletRequest mcpPost(String body) {
        return mcpPost(body.getBytes(StandardCharsets.UTF_8), MediaTypeValue.JSON);
    }

    private MockHttpServletRequest mcpPost(byte[] body, String contentType) {
        // 不用 setContentType：它会替请求解析字符集，遇到未知字符集直接抛，测不到过滤器对这种请求的处理。
        // 真实容器里 getContentType 就是从请求头读出来的原样字符串，这里照此直接给。
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/rag/mcp") {
            @Override
            public String getContentType() {
                return contentType;
            }
        };
        request.setContextPath("/api/rag");
        request.setServletPath("/mcp");
        request.setContent(body);
        return request;
    }

    /** 请求体一读就抛的 POST /mcp：用来证明过滤器没有碰请求体。给了 content 时声明长度照常可见 */
    private MockHttpServletRequest mcpPostUnreadable(byte[] content) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/rag/mcp") {
            @Override
            public ServletInputStream getInputStream() {
                return new UnreadableInputStream();
            }
        };
        request.setContextPath("/api/rag");
        request.setServletPath("/mcp");
        request.setContent(content);
        return request;
    }

    /** Content-Type 取值集中放这里，测试名里好对应 */
    private static final class MediaTypeValue {
        static final String JSON = "application/json";
        static final String JSON_LATIN1 = "application/json; charset=ISO-8859-1";
        static final String JSON_UNKNOWN_CHARSET = "application/json; charset=no-such-charset";
        static final String TEXT_PLAIN = "text/plain";
    }

    private static String toolCall(String toolName) {
        return "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"" + toolName + "\",\"arguments\":{\"query\":\"日志关键字\"}}}";
    }

    /**
     * 第二轮终审的绕过用例：工具名完全正常，只在 id 字符串里放一个原始字节。
     * 字节按 Latin-1 写进去（字符码 = 字节值），0xFF 不是合法的 UTF-8 起始字节。
     */
    private static byte[] toolCallWithRawByte(char rawByte, String toolName) {
        String text = "{\"jsonrpc\":\"2.0\",\"id\":\"a" + rawByte + "b\",\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"" + toolName + "\",\"arguments\":{\"windowMinutes\":5}}}";
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }

    /** 把一段合法 JSON 的开头补成指定字节数的完整 JSON-RPC 消息（全是 ASCII，字节数 = 字符数） */
    private static byte[] paddedTo(int size, String prefix, String suffix) {
        return (prefix + "x".repeat(size - prefix.length() - suffix.length()) + suffix)
                .getBytes(StandardCharsets.UTF_8);
    }

    private MockHttpServletResponse run(MockHttpServletRequest request, FilterChain chain) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain);
        return response;
    }

    private void assertBadRequest(MockHttpServletRequest request) throws Exception {
        CapturingChain chain = new CapturingChain();
        MockHttpServletResponse response = run(request, chain);
        assertEquals(400, response.getStatus());
        assertFalse(chain.invoked, "读不懂的请求体不能进链");
        JsonNode body = MAPPER.readTree(response.getContentAsString());
        assertEquals(400, body.path("code").asInt());
        assertEquals("请求体不是合法的 JSON-RPC 消息", body.path("message").asText());
    }

    private void assertPayloadTooLarge(MockHttpServletResponse response, RecordingChain chain) throws Exception {
        assertEquals(413, response.getStatus());
        assertFalse(chain.invoked, "超限的请求体不能进链");
        JsonNode body = MAPPER.readTree(response.getContentAsString());
        assertEquals(413, body.path("code").asInt());
        assertEquals("请求体过大", body.path("message").asText());
    }

    @Test
    void 普通用户调七个oo工具全部403且不进链() throws Exception {
        loginWith(CALL_AUTHORITY);
        for (String tool : OBSERVABILITY_TOOLS) {
            CapturingChain chain = new CapturingChain();
            MockHttpServletResponse response = run(mcpPost(toolCall(tool)), chain);
            assertEquals(403, response.getStatus(), tool);
            assertFalse(chain.invoked, tool);
            assertNotNull(response.getContentType(), tool);
            assertTrue(response.getContentType().startsWith("application/json"), tool);
            JsonNode body = MAPPER.readTree(response.getContentAsString());
            assertEquals(403, body.path("code").asInt(), tool);
            assertEquals("没有权限执行该操作", body.path("message").asText(), tool);
        }
    }

    @Test
    void 匿名请求不读请求体原请求直接进链由路径规则拒绝() throws Exception {
        // 第三轮终审：之前匿名请求的请求体也会在鉴权生效前被整体读进内存。现在没有身份就不读，401 由路径规则给
        MockHttpServletRequest request = mcpPostUnreadable(toolCall("oo_search_logs").getBytes(StandardCharsets.UTF_8));
        RecordingChain chain = new RecordingChain();
        MockHttpServletResponse response = run(request, chain);
        assertTrue(chain.invoked, "过滤器自己不拒绝匿名请求，交给后面的路径规则");
        assertSame(request, chain.request, "没有包装");
        assertEquals(200, response.getStatus(), "过滤器没有写响应");
        assertEquals(0, response.getContentLength());
    }

    @Test
    void 有身份但没有mcp调用权限时同样不读请求体() throws Exception {
        loginWith("chat:chat:send");
        MockHttpServletRequest request = mcpPostUnreadable(toolCall("oo_search_logs").getBytes(StandardCharsets.UTF_8));
        RecordingChain chain = new RecordingChain();
        MockHttpServletResponse response = run(request, chain);
        assertTrue(chain.invoked);
        assertSame(request, chain.request, "没有包装");
        assertEquals(200, response.getStatus(), "过滤器没有写响应");
    }

    @Test
    void 普通用户调knowledge工具放行且下游可以重复读到原始请求体() throws Exception {
        loginWith(CALL_AUTHORITY);
        byte[] body = toolCall("knowledge_retrieve").getBytes(StandardCharsets.UTF_8);
        CapturingChain chain = new CapturingChain();
        MockHttpServletResponse response = run(mcpPost(body, MediaTypeValue.JSON), chain);
        assertEquals(200, response.getStatus());
        assertTrue(chain.invoked);
        assertArrayEquals(body, chain.seen.body());
        assertArrayEquals(body, chain.seen.secondRead(), "MCP 控制器会再读一遍请求体，两次必须一致");
        assertFalse(chain.seen.finishedBeforeRead());
        assertTrue(chain.seen.finishedAfterRead());
    }

    @Test
    void 下游用getReader读包装请求时能读到原始请求体() throws Exception {
        loginWith(CALL_AUTHORITY);
        String body = toolCall("knowledge_retrieve");
        String[] read = new String[1];
        FilterChain chain = (servletRequest, servletResponse) ->
                read[0] = FileCopyUtils.copyToString(servletRequest.getReader());
        MockHttpServletResponse response = run(mcpPost(body.getBytes(StandardCharsets.UTF_8), MediaTypeValue.JSON), chain);
        assertEquals(200, response.getStatus());
        assertEquals(body, read[0]);
    }

    @Test
    void 普通用户tools_list与notifications放行() throws Exception {
        loginWith(CALL_AUTHORITY);
        String listBody = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}";
        CapturingChain listChain = new CapturingChain();
        run(mcpPost(listBody), listChain);
        assertTrue(listChain.invoked);
        assertArrayEquals(listBody.getBytes(StandardCharsets.UTF_8), listChain.seen.body());

        String notifyBody = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}";
        CapturingChain notifyChain = new CapturingChain();
        run(mcpPost(notifyBody), notifyChain);
        assertTrue(notifyChain.invoked);
    }

    @Test
    void 有看板权限的身份调oo工具放行() throws Exception {
        loginWith(CALL_AUTHORITY, DASHBOARD_AUTHORITY);
        CapturingChain chain = new CapturingChain();
        MockHttpServletResponse response = run(mcpPost(toolCall("oo_search_logs")), chain);
        assertEquals(200, response.getStatus());
        assertTrue(chain.invoked);
    }

    @Test
    void 批量请求里混入oo调用时整体被拒() throws Exception {
        loginWith(CALL_AUTHORITY);
        String batch = "[{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"},"
                + "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"oo_find_slow_traces\"}}]";
        CapturingChain chain = new CapturingChain();
        MockHttpServletResponse response = run(mcpPost(batch), chain);
        assertEquals(403, response.getStatus());
        assertFalse(chain.invoked);
    }

    @Test
    void 请求体不是合法json时400不进链() throws Exception {
        loginWith(CALL_AUTHORITY);
        assertBadRequest(mcpPost("not a json-rpc payload"));
    }

    @Test
    void 请求体里带非法utf8字节时400不进链() throws Exception {
        // 修复前：过滤器解析失败就放行，MCP 服务端把非法字节替换成 U+FFFD 照常执行 oo_* 工具
        loginWith(CALL_AUTHORITY);
        assertBadRequest(mcpPost(toolCallWithRawByte('\u00FF', "oo_service_health_summary"),
                MediaTypeValue.JSON));
        // 管理员也拦：这是协议层的拒绝，与身份无关
        loginWith(CALL_AUTHORITY, DASHBOARD_AUTHORITY);
        assertBadRequest(mcpPost(toolCallWithRawByte('\u00FF', "oo_service_health_summary"),
                MediaTypeValue.JSON));
    }

    @Test
    void 声明了ISO_8859_1字符集时按声明解码并照常判权() throws Exception {
        loginWith(CALL_AUTHORITY);
        // 0xE9 在 Latin-1 里是 é，按声明解码能读懂，所以不会落到 400，而是看到 oo_* 调用后 403
        CapturingChain chain = new CapturingChain();
        MockHttpServletResponse response =
                run(mcpPost(toolCallWithRawByte('\u00E9', "oo_search_logs"), MediaTypeValue.JSON_LATIN1), chain);
        assertEquals(403, response.getStatus());
        assertFalse(chain.invoked);
        // 同一个请求体不声明字符集（按 UTF-8 解）就是非法字节 → 400，两条路都不放行
        assertBadRequest(mcpPost(toolCallWithRawByte('\u00E9', "oo_search_logs"), MediaTypeValue.JSON));
    }

    @Test
    void 没有contentType或类型不是json时仍按utf8严格解码非法字节400() throws Exception {
        // 这两种请求 MCP 服务端会回落到 ISO-8859-1，读得懂 0xE9；过滤器仍按 UTF-8 严格解码，解不出来就 400。
        // 方向是安全的：宁可多拒，不会出现「过滤器放行、服务端却解析出 oo_* 调用」
        loginWith(CALL_AUTHORITY);
        assertBadRequest(mcpPost(toolCallWithRawByte('\u00E9', "oo_search_logs"), null));
        assertBadRequest(mcpPost(toolCallWithRawByte('\u00E9', "oo_search_logs"), MediaTypeValue.TEXT_PLAIN));
        // 同样没有 Content-Type、请求体是合法 UTF-8 时照常判权
        CapturingChain chain = new CapturingChain();
        MockHttpServletResponse response =
                run(mcpPost(toolCall("oo_search_logs").getBytes(StandardCharsets.UTF_8), null), chain);
        assertEquals(403, response.getStatus());
        assertFalse(chain.invoked);
    }

    @Test
    void 声明的字符集能正确解码时放行且请求体原样交给下游() throws Exception {
        loginWith(CALL_AUTHORITY, DASHBOARD_AUTHORITY);
        byte[] body = toolCallWithRawByte('\u00E9', "oo_search_logs");
        CapturingChain chain = new CapturingChain();
        MockHttpServletResponse response = run(mcpPost(body, MediaTypeValue.JSON_LATIN1), chain);
        assertEquals(200, response.getStatus());
        assertTrue(chain.invoked);
        assertArrayEquals(body, chain.seen.body());
    }

    @Test
    void 未知字符集或格式错误的contentType时400不进链() throws Exception {
        loginWith(CALL_AUTHORITY);
        assertBadRequest(mcpPost(toolCall("knowledge_retrieve").getBytes(StandardCharsets.UTF_8),
                MediaTypeValue.JSON_UNKNOWN_CHARSET));
        assertBadRequest(mcpPost(toolCall("knowledge_retrieve").getBytes(StandardCharsets.UTF_8),
                "this is not a media type"));
    }

    @Test
    void 请求体后面还跟着第二个值时400不进链() throws Exception {
        loginWith(CALL_AUTHORITY);
        // 第一个值无害、第二个值调 oo_*：只读第一棵树就放行的话，服务端看到的是两段内容
        String twoValues = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"
                + "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"oo_search_logs\"}}";
        assertBadRequest(mcpPost(twoValues));
    }

    @Test
    void 对象里有重复键时400不进链() throws Exception {
        loginWith(CALL_AUTHORITY);
        String duplicated = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\","
                + "\"method\":\"tools/call\",\"params\":{\"name\":\"oo_search_logs\"}}";
        assertBadRequest(mcpPost(duplicated));
    }

    @Test
    void 空请求体或顶层是标量时400不进链() throws Exception {
        loginWith(CALL_AUTHORITY);
        assertBadRequest(mcpPost(new byte[0], MediaTypeValue.JSON));
        assertBadRequest(mcpPost("   ".getBytes(StandardCharsets.UTF_8), MediaTypeValue.JSON));
        for (String scalar : new String[]{"123", "\"text\"", "null", "true"}) {
            assertBadRequest(mcpPost(scalar));
        }
    }

    @Test
    void tools_call的结构不合协议时400不进链() throws Exception {
        loginWith(CALL_AUTHORITY);
        // 工具名不是字符串：过滤器按文本取不到 oo_ 前缀，不能因此当成「没调 oo_*」放行
        assertBadRequest(mcpPost("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\","
                + "\"params\":{\"name\":[\"oo_search_logs\"]}}"));
        // params 不是对象、method 不是字符串、批量里有非对象，同样是读不懂的请求体
        assertBadRequest(mcpPost("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":\"oo_search_logs\"}"));
        assertBadRequest(mcpPost("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":[\"tools/call\"],"
                + "\"params\":{\"name\":\"oo_search_logs\"}}"));
        assertBadRequest(mcpPost("[{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"},\"not a message\"]"));
    }

    @Test
    void 没有params或没有name的tools_call不构成工具调用放行() throws Exception {
        loginWith(CALL_AUTHORITY);
        CapturingChain chain = new CapturingChain();
        MockHttpServletResponse response = run(mcpPost("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\"}"), chain);
        assertEquals(200, response.getStatus());
        assertTrue(chain.invoked);
    }

    @Test
    void 声明长度超过上限时413且不读请求体() throws Exception {
        // 有看板权限也一样：上限是协议层的保护，与身份无关
        loginWith(CALL_AUTHORITY, DASHBOARD_AUTHORITY);
        MockHttpServletRequest request = mcpPostUnreadable(new byte[MAX_BODY_BYTES + 1]);
        RecordingChain chain = new RecordingChain();
        assertPayloadTooLarge(run(request, chain), chain);
    }

    @Test
    void 拿不到长度的请求按有界读取超限同样是413() throws Exception {
        loginWith(CALL_AUTHORITY);
        // 分块传输：容器看不到 Content-Length（返回 -1），只能靠多读一个字节发现超限
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/rag/mcp") {
            @Override
            public long getContentLengthLong() {
                return -1;
            }

            @Override
            public int getContentLength() {
                return -1;
            }
        };
        request.setContextPath("/api/rag");
        request.setServletPath("/mcp");
        request.setContent(new byte[MAX_BODY_BYTES + 1]);
        RecordingChain chain = new RecordingChain();
        assertPayloadTooLarge(run(request, chain), chain);
    }

    @Test
    void 请求体正好等于上限时照常判权并完整交给下游() throws Exception {
        loginWith(CALL_AUTHORITY);
        // 正好上限的 tools/list：放行，下游读到的就是完整的原请求体
        byte[] exactlyLimit = paddedTo(MAX_BODY_BYTES,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"pad\":\"", "\"}");
        assertEquals(MAX_BODY_BYTES, exactlyLimit.length);
        CapturingChain chain = new CapturingChain();
        MockHttpServletResponse response = run(mcpPost(exactlyLimit, MediaTypeValue.JSON), chain);
        assertEquals(200, response.getStatus());
        assertTrue(chain.invoked);
        assertEquals(MAX_BODY_BYTES, chain.seen.body().length);
        assertArrayEquals(exactlyLimit, chain.seen.body());

        // 正好上限的 oo_* 调用同样被拦：上限内的请求体是完整解析的，不是只读了前面一截
        byte[] exactlyLimitDenied = paddedTo(MAX_BODY_BYTES,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"oo_search_logs\",\"arguments\":{\"pad\":\"",
                "\"}}}");
        chain = new CapturingChain();
        response = run(mcpPost(exactlyLimitDenied, MediaTypeValue.JSON), chain);
        assertEquals(403, response.getStatus());
        assertFalse(chain.invoked);
    }

    @Test
    void get请求不读请求体直接放行() throws Exception {
        loginWith(CALL_AUTHORITY);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/rag/mcp");
        request.setContextPath("/api/rag");
        request.setServletPath("/mcp");
        CapturingChain chain = new CapturingChain();
        run(request, chain);
        assertTrue(chain.invoked);
        // 没有包装：下游拿到的就是原请求对象
        assertSame(request, chain.seen.request());
    }

    @Test
    void 非mcp路径的post放行且不包装() throws Exception {
        loginWith(CALL_AUTHORITY);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/rag/chat/stream");
        request.setContextPath("/api/rag");
        request.setServletPath("/chat/stream");
        request.setContent(toolCall("oo_search_logs").getBytes(StandardCharsets.UTF_8));
        CapturingChain chain = new CapturingChain();
        run(request, chain);
        assertTrue(chain.invoked);
        assertSame(request, chain.seen.request());
    }

    @Test
    void servletPath为空时按requestUri剥离contextPath识别mcp端点() throws Exception {
        loginWith(CALL_AUTHORITY);
        MockHttpServletRequest request = mcpPost(toolCall("oo_search_logs"));
        request.setServletPath("");
        CapturingChain chain = new CapturingChain();
        MockHttpServletResponse response = run(request, chain);
        assertEquals(403, response.getStatus());
        assertFalse(chain.invoked);
    }

    @Test
    void apiKey服务身份默认调不了oo工具() throws Exception {
        McpApiKeyAuthenticationFilter keyFilter = new McpApiKeyAuthenticationFilter("test-mcp-key-001");
        CapturingChain chain = new CapturingChain();
        MockHttpServletRequest request = mcpPost(toolCall("oo_search_logs"));
        request.addHeader("X-API-Key", "test-mcp-key-001");
        MockHttpServletResponse response = new MockHttpServletResponse();
        keyFilter.doFilter(request, response,
                (servletRequest, servletResponse) -> filter.doFilter(servletRequest, servletResponse, chain));
        assertEquals(403, response.getStatus());
        assertFalse(chain.invoked);
    }

    @Test
    void apiKey打开可观测工具开关后服务身份可调oo工具() throws Exception {
        McpApiKeyAuthenticationFilter keyFilter =
                new McpApiKeyAuthenticationFilter("test-mcp-key-001", true);
        CapturingChain chain = new CapturingChain();
        MockHttpServletRequest request = mcpPost(toolCall("oo_search_logs"));
        request.addHeader("X-API-Key", "test-mcp-key-001");
        MockHttpServletResponse response = new MockHttpServletResponse();
        keyFilter.doFilter(request, response,
                (servletRequest, servletResponse) -> filter.doFilter(servletRequest, servletResponse, chain));
        assertEquals(200, response.getStatus());
        assertTrue(chain.invoked);
    }
}
