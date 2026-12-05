package com.jjx.customer.platform.auth.filter;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 请求的应用内路径（去掉 contextPath 之后的部分）。两个 MCP 过滤器都靠它识别 /mcp 端点，口径必须一致。
 *
 * <p>优先取 servletPath；它为空时（某些容器或包装方式下拿不到）从 requestURI 剥离 contextPath。</p>
 */
final class McpRequestPaths {

    private McpRequestPaths() {
    }

    static String appPath(HttpServletRequest request) {
        String path = request.getServletPath();
        if (path != null && !path.isEmpty()) {
            return path;
        }
        String requestUri = request.getRequestURI();
        if (requestUri == null) {
            return "";
        }
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && requestUri.startsWith(contextPath)) {
            return requestUri.substring(contextPath.length());
        }
        return requestUri;
    }
}
