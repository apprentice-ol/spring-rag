package com.jjx.customer.platform.auth.filter;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.json.JsonMapper;
import jakarta.servlet.ReadListener;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * MCP 协议端点（{@code /mcp}）上的工具级授权：外部调用方用 {@code tools/call} 调 OpenObserve 诊断工具
 * （{@code oo_*}，查全体用户的日志与链路）时，要求当前身份有 {@link #OBSERVABILITY_TOOL_AUTHORITY}。
 *
 * <p>为什么拦在 /mcp 入口而不是工具方法里：{@code oo_*} 工具有三类调用方——对外的 MCP 端点、
 * 可观测看板接口（控制器上已有权限校验）、内置运维诊断 Agent（聊天入口按 {@code ops:diagnose:run} 判）。
 * 只有对外 MCP 这一条曾经是「拿普通用户 token 或 API Key 就能任意检索全体用户数据」的旁路
 * （2026-12-04 终审发现），所以在这条入口上收口。</p>
 *
 * <p>只处理 POST（JSON-RPC 消息）。请求体先整体读出再交给后面的 MCP 控制器，所以放行时传的是包装请求；
 * {@code tools/list} 不拦（只暴露工具名与说明），身份够权限时原样放行。挂在 {@link JwtAuthFilter}
 * 之后，此时用户身份或 API Key 服务身份都已写入 {@code SecurityContext}。</p>
 *
 * <p><b>读不懂的请求体一律 400，不放行。</b>过滤器和 MCP 服务端看到必须是同一份请求体：服务端解码非法字节时
 * 替换成 U+FFFD 继续处理，过滤器这边如果解析失败就放行，请求体里塞一个非法字节就能绕过判权
 * （2026-12-04 第二轮终审发现）。所以这里按服务端同一口径取字符集解码，解码或解析失败都直接拒绝。</p>
 *
 * <p><b>先判身份，再读请求体，读有上限。</b>匿名或没有 {@link #MCP_CALL_AUTHORITY} 的请求走不到 MCP 控制器
 * （会被后面的路径规则回 401 / 403），这里不读它们的请求体，原请求直接进链；能进 /mcp 的请求最多读
 * {@link #MAX_BODY_BYTES} 个字节，超过回 413。2026-12-04 第三轮终审发现：之前匿名的大请求体也会在鉴权
 * 生效前被整体读进内存，而网关允许 200 MB 的请求体、堆只有 512 ~ 768 MB。</p>
 */
public class McpToolCallAuthorizationFilter extends OncePerRequestFilter {

    /** 调 oo_* 工具需要的权限：能看可观测看板的人，才能通过 MCP 查同一份日志与链路 */
    public static final String OBSERVABILITY_TOOL_AUTHORITY = "observe:dashboard:view";

    /** 能访问 /mcp 的权限码，与 SecurityConfig 里 /mcp 的路径规则共用这一个定义 */
    public static final String MCP_CALL_AUTHORITY = "observe:mcp:call";

    /** 判权时读请求体的上限（1 MB）：JSON-RPC 消息只有几 KB，超过的不读、直接 413 */
    public static final int MAX_BODY_BYTES = 1024 * 1024;

    private static final String OBSERVABILITY_TOOL_PREFIX = "oo_";
    private static final String TOOL_CALL_METHOD = "tools/call";
    private static final String FORBIDDEN_MESSAGE = "没有权限执行该操作";
    private static final String MALFORMED_MESSAGE = "请求体不是合法的 JSON-RPC 消息";
    private static final String TOO_LARGE_MESSAGE = "请求体过大";

    /**
     * 只读一棵 JSON 树，后面不能再跟第二个值，对象里不能有重复键。比 MCP 服务端的解析严格：
     * 严出来只会多拒请求，不会漏放——这里读到的调用一定是服务端实际执行的那一些。
     * 自己建 mapper 而不用应用的那个：这里只要最严格的默认行为，不该跟着业务侧的 Jackson 配置变。
     */
    private static final ObjectReader STRICT_READER = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build()
            .reader();

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (!"POST".equalsIgnoreCase(request.getMethod()) || !"/mcp".equals(McpRequestPaths.appPath(request))) {
            filterChain.doFilter(request, response);
            return;
        }
        // 匿名或没有 /mcp 访问权限的请求会被路径规则拒绝，轮不到这里判权：不读请求体，原请求进链
        if (!hasAuthority(MCP_CALL_AUTHORITY)) {
            filterChain.doFilter(request, response);
            return;
        }
        CachedBodyRequest cached;
        try {
            cached = new CachedBodyRequest(request);
        } catch (RequestTooLargeException e) {
            writeJson(response, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE, TOO_LARGE_MESSAGE);
            return;
        }
        String deniedTool;
        try {
            deniedTool = firstDeniedTool(parse(cached.getCachedBody(), request.getContentType()));
        } catch (IOException | RuntimeException e) {
            writeJson(response, HttpServletResponse.SC_BAD_REQUEST, MALFORMED_MESSAGE);
            return;
        }
        if (deniedTool != null) {
            writeJson(response, HttpServletResponse.SC_FORBIDDEN, FORBIDDEN_MESSAGE);
            return;
        }
        filterChain.doFilter(cached, response);
    }

    /**
     * 取字符集的口径与 MCP 服务端对齐：Content-Type 声明了字符集就用它；没声明时服务端按 UTF-8 读 JSON，
     * 但请求没有 Content-Type、或类型不是 JSON（如 text/plain）时，服务端会回落到 ISO-8859-1，这里仍按 UTF-8。
     * 这一点比服务端严，方向是安全的：非 ASCII 字节在两种解码下都只可能落在字符串里面或外面，JSON 的结构
     * （工具名在哪、叫什么）不会变；UTF-8 解不出来的字节这里直接 400，而服务端本来会当成 Latin-1 字符继续解析。
     * 解码、解析任何一步失败都抛出去，由调用方回 400。
     */
    private static JsonNode parse(byte[] body, String contentType) throws IOException {
        Charset charset = StandardCharsets.UTF_8;
        if (contentType != null && !contentType.isBlank()) {
            MediaType mediaType = MediaType.parseMediaType(contentType);
            if (mediaType.getCharset() != null) {
                charset = mediaType.getCharset();
            }
        }
        CharsetDecoder decoder = charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        String text = decoder.decode(ByteBuffer.wrap(body)).toString();
        if (text.isBlank()) {
            throw new IOException("请求体为空");
        }
        JsonNode root = STRICT_READER.readTree(text);
        // JSON-RPC 消息是对象，批量是数组；其余（标量、null）不可能是合法消息
        if (root == null || !(root.isObject() || root.isArray())) {
            throw new IOException("顶层不是 JSON-RPC 消息或批量");
        }
        return root;
    }

    /**
     * 单条或批量消息里第一个无权调用的 oo_* 工具名；没有调用 oo_*、或身份有权限时返回 null。
     * 消息结构不合协议（批量里有非对象、method 或工具名不是字符串、params 不是对象）时抛出，由调用方回 400。
     */
    private String firstDeniedTool(JsonNode root) throws IOException {
        List<JsonNode> messages = new ArrayList<>();
        if (root.isArray()) {
            for (JsonNode element : root) {
                messages.add(element);
            }
        } else {
            messages.add(root);
        }
        for (JsonNode message : messages) {
            String toolName = calledObservabilityTool(message);
            if (toolName != null) {
                return toolName;
            }
        }
        return null;
    }

    /** 这条 JSON-RPC 消息若是在调 oo_* 工具且当前身份没有权限，返回工具名；否则返回 null */
    private String calledObservabilityTool(JsonNode message) throws IOException {
        if (message == null || !message.isObject()) {
            throw new IOException("批量里的消息不是对象");
        }
        JsonNode method = message.get("method");
        // 没有 method 的是通知或响应，调不了工具，交给服务端按协议处理
        if (method == null || method.isNull()) {
            return null;
        }
        if (!method.isTextual()) {
            throw new IOException("method 不是字符串");
        }
        if (!TOOL_CALL_METHOD.equals(method.textValue())) {
            return null;
        }
        JsonNode params = message.get("params");
        // 没有 params 或 name 的 tools/call 调不了任何工具，交给服务端按协议报错
        if (params == null || params.isNull()) {
            return null;
        }
        if (!params.isObject()) {
            throw new IOException("params 不是对象");
        }
        JsonNode name = params.get("name");
        if (name == null || name.isNull()) {
            return null;
        }
        if (!name.isTextual()) {
            throw new IOException("工具名不是字符串");
        }
        if (!name.textValue().startsWith(OBSERVABILITY_TOOL_PREFIX) || hasAuthority(OBSERVABILITY_TOOL_AUTHORITY)) {
            return null;
        }
        return name.textValue();
    }

    /** 当前身份是否持有某个权限码；没有身份时为 false（与路径规则只看 authorities 的口径一致） */
    private static boolean hasAuthority(String code) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) {
            return false;
        }
        for (GrantedAuthority authority : authentication.getAuthorities()) {
            if (code.equals(authority.getAuthority())) {
                return true;
            }
        }
        return false;
    }

    /** 与 SecurityConfig 的 401 / 403 同形，调用方按同一种结构解析 */
    private void writeJson(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"code\":" + status + ",\"message\":\"" + message + "\"}");
    }

    /** 请求体超过上限。单独一个类型，好和「读的时候出错」分开处理 */
    private static final class RequestTooLargeException extends IOException {

        RequestTooLargeException() {
            super("请求体超过 " + MAX_BODY_BYTES + " 字节");
        }
    }

    /** 请求体已读完的请求：授权判断读了一遍，后面的 MCP 控制器还要再读，所以从缓存里重新给流 */
    private static final class CachedBodyRequest extends HttpServletRequestWrapper {

        private final byte[] body;

        CachedBodyRequest(HttpServletRequest request) throws IOException {
            super(request);
            // 声明了长度的先看长度；分块传输拿不到长度（返回 -1），靠多读一个字节的有界读取兜底
            if (request.getContentLengthLong() > MAX_BODY_BYTES) {
                throw new RequestTooLargeException();
            }
            // 只读不关：原始请求的输入流由容器负责关闭
            body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
            if (body.length > MAX_BODY_BYTES) {
                throw new RequestTooLargeException();
            }
        }

        byte[] getCachedBody() {
            return body;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream buffer = new ByteArrayInputStream(body);
            return new CachedServletInputStream(buffer);
        }

        @Override
        public BufferedReader getReader() {
            // 走到这里的请求字符集都已校验过，这里兜住是为了不让包装请求在异常输入上再抛未检查异常
            Charset charset = StandardCharsets.UTF_8;
            String encoding = getCharacterEncoding();
            if (encoding != null) {
                try {
                    charset = Charset.forName(encoding);
                } catch (IllegalCharsetNameException | UnsupportedCharsetException e) {
                    // 字符集名不合法或不支持：仍按 UTF-8 读
                }
            }
            return new BufferedReader(new InputStreamReader(getInputStream(), charset));
        }
    }

    private static final class CachedServletInputStream extends ServletInputStream {

        private final InputStream delegate;

        CachedServletInputStream(InputStream delegate) {
            this.delegate = delegate;
        }

        @Override
        public boolean isFinished() {
            try {
                return delegate.available() == 0;
            } catch (IOException e) {
                return true;
            }
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener listener) {
            // 同步读取，不使用异步监听
        }

        @Override
        public int read() throws IOException {
            return delegate.read();
        }

        @Override
        public int read(byte[] bytes, int off, int len) throws IOException {
            return delegate.read(bytes, off, len);
        }
    }
}
