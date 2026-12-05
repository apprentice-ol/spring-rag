package com.jjx.customer.platform.config;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * trace 采集范围的配置（prefix {@code telemetry.tracing}），装配见 {@link TraceRootPolicyConfig}。
 *
 * @param httpRoots 会新开一条 trace 的 HTTP 入口，每一项是「方法 + 路径前缀」或只写路径前缀（任意方法），
 *                  例如 {@code POST /chat/stream}、{@code /mcp}。不在这个列表里的 HTTP 请求整棵不产生 span。
 *                  不配置（null / 空）时不做限制，HTTP 入口全部采集。
 */
@ConfigurationProperties(prefix = "telemetry.tracing")
public record TraceRootProperties(List<String> httpRoots) {
}
