package com.jjx.customer.platform.business.orchestration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jjx.customer.platform.business.engine.PromptFingerprintResolver;
import com.jjx.customer.platform.cache.CacheFrequencyPolicy;
import com.jjx.customer.platform.cache.CacheProperties;
import com.jjx.customer.platform.cache.CacheStore;
import com.jjx.customer.platform.cache.DocumentVersionStamp;
import com.jjx.customer.platform.cache.FrequencyTracker;
import com.jjx.customer.platform.delivery.DeliveryPort;
import com.jjx.customer.platform.delivery.DeliveryPortFactory;
import com.jjx.customer.platform.document.AccessScope;
import com.jjx.customer.platform.document.DocumentAccessResolver;
import com.jjx.customer.platform.knowledge.retrieval.SearchContext;
import com.jjx.customer.platform.knowledge.retrieval.SemanticAnswerCache;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

/**
 * AnswerCacheCoordinator 范围隔离单测：
 * 验证 resolveScopeKey / answerCacheKey / replaySemanticIfHit / storeAnswer 对 scopeKey 的透传与 "none" 跳过。
 */
class AnswerCacheCoordinatorTest {

    private CacheStore cacheStore;
    private CacheProperties cacheProperties;
    private FrequencyTracker frequencyTracker;
    private CacheFrequencyPolicy frequencyPolicy;
    private SemanticAnswerCache semanticAnswerCache;
    private DocumentVersionStamp docverStamp;
    private PromptFingerprintResolver promptFingerprintResolver;
    private DeliveryPortFactory<Object> deliveryPortFactory;
    private DeliveryPort deliveryPort;
    @SuppressWarnings("unchecked")
    private ObjectProvider<DocumentAccessResolver> accessResolverProvider;
    private DocumentAccessResolver accessResolver;

    private AnswerCacheCoordinator<Object> coordinator;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        cacheStore = mock(CacheStore.class);
        cacheProperties = new CacheProperties();
        cacheProperties.setEnabled(true);
        cacheProperties.getAnswer().setEnabled(true);
        cacheProperties.getSemantic().setEnabled(true);
        frequencyTracker = mock(FrequencyTracker.class);
        frequencyPolicy = new CacheFrequencyPolicy(cacheProperties);
        semanticAnswerCache = mock(SemanticAnswerCache.class);
        docverStamp = mock(DocumentVersionStamp.class);
        promptFingerprintResolver = mock(PromptFingerprintResolver.class);
        deliveryPortFactory = mock(DeliveryPortFactory.class);
        deliveryPort = mock(DeliveryPort.class);
        accessResolverProvider = mock(ObjectProvider.class);
        accessResolver = mock(DocumentAccessResolver.class);

        when(docverStamp.current(anyString())).thenReturn(3L);
        when(promptFingerprintResolver.promptHash(anyString())).thenReturn("prompt-hash-1");
        when(deliveryPortFactory.begin(any(), any(), any(), any(), any(), any())).thenReturn(deliveryPort);
        when(accessResolverProvider.getIfAvailable()).thenReturn(accessResolver);

        coordinator = new AnswerCacheCoordinator<>(
                cacheStore,
                cacheProperties,
                frequencyTracker,
                frequencyPolicy,
                semanticAnswerCache,
                new ObjectMapper(),
                docverStamp,
                promptFingerprintResolver,
                deliveryPortFactory,
                accessResolverProvider);
    }

    @Test
    void resolveScopeKey_无Provider退回all_有Provider返回当前用户范围指纹() {
        when(accessResolverProvider.getIfAvailable()).thenReturn(null);
        assertEquals("all", coordinator.resolveScopeKey());

        AccessScope incScope = AccessScope.include(List.of("d-1"));
        when(accessResolverProvider.getIfAvailable()).thenReturn(accessResolver);
        when(accessResolver.resolveCurrentUserScope()).thenReturn(incScope);
        assertEquals(incScope.scopeKey(), coordinator.resolveScopeKey());
    }

    @Test
    void answerCacheKey_不同scopeKey产出不同键_none返回null() {
        SearchContext ctx = SearchContext.builder().query("怎么冲红").build();
        String keyAll = coordinator.answerCacheKey("怎么冲红", ctx, "knowledge", "all");
        String keyInc = coordinator.answerCacheKey("怎么冲红", ctx, "knowledge", "inc:1111");
        String keyNone = coordinator.answerCacheKey("怎么冲红", ctx, "knowledge", "none");

        assertNotNull(keyAll);
        assertNotNull(keyInc);
        assertNotEquals(keyAll, keyInc);
        assertNull(keyNone, "0 可见文档不走答案缓存");
    }

    @Test
    void replaySemanticIfHit_透传scopeKey_none直接跳过不查语义缓存() {
        assertFalse(coordinator.replaySemanticIfHit("怎么冲红", "knowledge", "k1", "c1", new Object(), "t1", "none"));
        verify(semanticAnswerCache, never()).lookup(anyString(), anyString(), anyString(), anyString());

        when(semanticAnswerCache.lookup("怎么冲红", "knowledge", "prompt-hash-1", "inc:2222"))
                .thenReturn(Optional.of(new SemanticAnswerCache.SemanticHit("答案", "[]", 88L)));
        assertTrue(coordinator.replaySemanticIfHit("怎么冲红", "knowledge", "k1", "c1", new Object(), "t1", "inc:2222"));
        verify(semanticAnswerCache).lookup("怎么冲红", "knowledge", "prompt-hash-1", "inc:2222");
        verify(cacheStore).put(eq("k1"), anyString(), any(), eq("answer"));
    }

    @Test
    void storeAnswer_透传scopeKey_none与非cacheable均跳过两层写回() {
        coordinator.storeAnswer("k1", "答案", "[]", "knowledge", "怎么冲红", 88L, true, "none");
        coordinator.storeAnswer("k1", "答案", "[]", "knowledge", "怎么冲红", 88L, false, "inc:3333");
        verify(cacheStore, never()).put(anyString(), anyString(), any(), anyString());
        verify(semanticAnswerCache, never()).store(anyString(), anyString(), any(), anyString(), anyString(), anyLong(), anyString());

        coordinator.storeAnswer("k1", "答案", "[]", "knowledge", "怎么冲红", 88L, true, "inc:3333");
        verify(cacheStore).put(eq("k1"), anyString(), any(), eq("answer"));
        verify(semanticAnswerCache).store("怎么冲红", "答案", "[]", "knowledge", "prompt-hash-1", 88L, "inc:3333");
    }
}
