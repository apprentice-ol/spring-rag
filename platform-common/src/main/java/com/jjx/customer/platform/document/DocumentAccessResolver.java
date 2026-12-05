package com.jjx.customer.platform.document;

/**
 * 文档可见范围解析（SPI）：按当前登录用户算出其对库内文档的可见范围。
 *
 * <p>方向：编排 / 检索 / 目录层依赖本接口；platform-ingestion 提供实现
 * （sa_document + sa_doc_collection + sa_doc_acl 三方判定的落地）。
 * 无登录身份时由实现决定语义（通常仅 PUBLIC 可见），本接口不抛异常。</p>
 */
public interface DocumentAccessResolver {

    /** 当前用户的文档可见范围（批量一次查库实现，热路径调用方直接用它过滤 SQL） */
    AccessScope resolveCurrentUserScope();
}
