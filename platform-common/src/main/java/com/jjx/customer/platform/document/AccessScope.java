package com.jjx.customer.platform.document;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;

/**
 * 当前用户对库内文档的可见范围（值对象）：检索 / 列表按它过滤，缓存 key 按它派生。
 *
 * <p>四种形态：ALL（全可见）、NONE（全不可见）、INCLUDE（只可见 docIds 内的）、
 * EXCLUDE（除 docIds 外都可见）。INCLUDE / EXCLUDE 之间的选择由调用方按集合大小定
 * （可见数少用 INCLUDE、不可见数少用 EXCLUDE），让热路径的 SQL IN 列表尽量短。</p>
 *
 * <p>{@link #scopeKey()} 是范围的确定性指纹（SHA-256 前 24 位）：同一可见范围永远算出同一个
 * key，检索 / 答案缓存可以把"用户视角"拼进缓存 key 而不会为同一范围重复缓存。
 * 只经静态工厂构造（canonical 入口收敛在工厂里，docIds 固定为不可变有序集合）。</p>
 */
public final class AccessScope {

    public enum Mode {
        /** 全部可见（read-all 权限或库里没有任何 PRIVATE 数据） */
        ALL,
        /** 仅 docIds 内可见 */
        INCLUDE,
        /** 除 docIds 外都可见 */
        EXCLUDE,
        /** 全部不可见 */
        NONE
    }

    private static final String FINGERPRINT_SEPARATOR = ",";

    private final Mode mode;

    /** 不可变有序集合（字典序）：INCLUDE=可见集 / EXCLUDE=不可见集 / ALL、NONE=空集 */
    private final Set<String> docIds;

    /** 范围确定性指纹：all / none / inc:{sha256 前 24 位} / exc:{sha256 前 24 位} */
    private final String scopeKey;

    private AccessScope(Mode mode, Set<String> docIds, String scopeKey) {
        this.mode = mode;
        this.docIds = docIds;
        this.scopeKey = scopeKey;
    }

    /** 全可见（docIds 为空集） */
    public static AccessScope all() {
        return new AccessScope(Mode.ALL, Set.of(), "all");
    }

    /** 全不可见（docIds 为空集） */
    public static AccessScope none() {
        return new AccessScope(Mode.NONE, Set.of(), "none");
    }

    /** 仅可见给定文档（入参去重 + 字典序，保证 scopeKey 确定性） */
    public static AccessScope include(Collection<String> docIds) {
        Set<String> ids = immutableOrdered(docIds);
        return new AccessScope(Mode.INCLUDE, ids, "inc:" + fingerprint(ids));
    }

    /** 除给定文档外都可见（入参去重 + 字典序，保证 scopeKey 确定性） */
    public static AccessScope exclude(Collection<String> docIds) {
        Set<String> ids = immutableOrdered(docIds);
        return new AccessScope(Mode.EXCLUDE, ids, "exc:" + fingerprint(ids));
    }

    public Mode mode() {
        return mode;
    }

    public Set<String> docIds() {
        return docIds;
    }

    public String scopeKey() {
        return scopeKey;
    }

    public boolean isAll() {
        return mode == Mode.ALL;
    }

    public boolean isNone() {
        return mode == Mode.NONE;
    }

    /** 单篇文档在当前范围内是否可见 */
    public boolean allows(String docId) {
        if (mode == Mode.ALL) {
            return true;
        }
        if (mode == Mode.NONE) {
            return false;
        }
        if (mode == Mode.INCLUDE) {
            return docIds.contains(docId);
        }
        return !docIds.contains(docId);
    }

    /** 不可变有序集合（字典序）：迭代顺序确定，scopeKey 才能对同一范围稳定复现 */
    private static Set<String> immutableOrdered(Collection<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return Set.of();
        }
        return Collections.unmodifiableSet(new TreeSet<>(ids));
    }

    /**
     * 范围指纹：docIds 按字典序拼接后取 SHA-256 前 24 位十六进制。
     * MessageDigest 非线程安全，方法内新建实例，不做共享。
     */
    private static String fingerprint(Set<String> ids) {
        StringBuilder joined = new StringBuilder();
        boolean first = true;
        for (String id : ids) {
            if (first) {
                first = false;
            } else {
                joined.append(FINGERPRINT_SEPARATOR);
            }
            joined.append(id);
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(joined.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.substring(0, 24);
        } catch (NoSuchAlgorithmException e) {
            // JDK 必带 SHA-256，走到这里只能是 JVM 环境异常；包装重抛保留原因
            throw new IllegalStateException("SHA-256 摘要算法不可用", e);
        }
    }

    @Override
    public String toString() {
        return "AccessScope{mode=" + mode + ", docIds=" + docIds.size() + ", scopeKey=" + scopeKey + "}";
    }
}
