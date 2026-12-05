package com.jjx.customer.platform.auth.security;

import com.jjx.ai.llmobservability.observation.propagation.ContextPropagator;
import com.jjx.customer.platform.auth.config.AuthContextPropagationConfiguration;
import com.jjx.customer.platform.common.auth.AuthPrincipal;
import com.jjx.customer.platform.common.auth.CurrentUserHolder;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 当前用户身份跨线程传播的守护测试：{@code ContextPropagator.wrap(...)} 包装的任务
 * 在别的线程上要能读到父线程的身份，且任务收尾后复用线程不残留（不串身份）。
 *
 * <p>accessor 没注册、或 {@code setValue()}（无参）没覆写导致恢复链抛异常，这里都会红。</p>
 */
class CurrentUserContextAccessorTest {

    @BeforeAll
    static void registerAccessor() {
        new AuthContextPropagationConfiguration().afterPropertiesSet();
    }

    @Test
    void 包装后的任务在线程池工作线程读到身份且复用线程无残留() throws Exception {
        AuthPrincipal principal = new AuthPrincipal("u9", "cross-user", "跨线程用户", Set.of("USER"));
        CurrentUserHolder.set(principal);

        AtomicReference<AuthPrincipal> seenInTask = new AtomicReference<>();
        AtomicReference<String> taskThreadName = new AtomicReference<>();
        AtomicReference<AuthPrincipal> seenOnReusedThread = new AtomicReference<>();
        AtomicReference<String> reusedThreadName = new AtomicReference<>();

        // 规范禁用 Executors.*，手工建单线程池：两次提交保证落在同一条复用工作线程
        ThreadPoolExecutor pool = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>());
        try {
            pool.submit(ContextPropagator.wrap(() -> {
                seenInTask.set(CurrentUserHolder.get());
                taskThreadName.set(Thread.currentThread().getName());
            })).get(5, TimeUnit.SECONDS);
            // 第二个任务不包装：读到身份说明上一个任务的收尾没清理干净
            pool.submit(() -> {
                seenOnReusedThread.set(CurrentUserHolder.get());
                reusedThreadName.set(Thread.currentThread().getName());
            }).get(5, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
            CurrentUserHolder.clear();
        }

        assertEquals(principal, seenInTask.get(), "包装任务在工作线程上应读到父线程的身份");
        assertNotNull(taskThreadName.get());
        assertNotEquals(Thread.currentThread().getName(), taskThreadName.get(),
                "任务应确实跑在工作线程上, 实际=" + taskThreadName.get());
        assertEquals(taskThreadName.get(), reusedThreadName.get(), "两次提交应落在同一条复用工作线程");
        assertNull(seenOnReusedThread.get(), "任务结束后复用线程不应残留上一个任务的身份");
        assertNull(CurrentUserHolder.get(), "测试线程自己也不应残留身份");
    }

    @Test
    void 包装后的任务在虚拟线程读到身份且身份清掉后不再传播() throws Exception {
        AuthPrincipal principal = new AuthPrincipal("u2", "vt-user", "虚拟线程用户", Set.of("USER"));
        CurrentUserHolder.set(principal);

        AtomicReference<AuthPrincipal> seenInTask = new AtomicReference<>();
        AtomicReference<String> taskThreadName = new AtomicReference<>();
        Thread worker = Thread.ofVirtual().name("vt-auth-check").start(ContextPropagator.wrap(() -> {
            seenInTask.set(CurrentUserHolder.get());
            taskThreadName.set(Thread.currentThread().getName());
        }));
        worker.join(TimeUnit.SECONDS.toMillis(5));

        assertTrue(worker.isVirtual(), "任务应跑在虚拟线程上");
        assertEquals("vt-auth-check", taskThreadName.get(), "任务应确实跑在指定的虚拟线程上");
        assertEquals(principal, seenInTask.get(), "虚拟线程任务应读到父线程的身份");
        assertEquals(principal, CurrentUserHolder.get(), "虚拟线程任务的收尾不应动父线程自己的身份");

        // 虚拟线程不复用，"结束后清理"在这条链上的等价验证：父线程身份清掉之后，
        // 再包装的任务快照里没有身份，新线程读到 null——残留会在这里现形
        CurrentUserHolder.clear();
        AtomicReference<AuthPrincipal> seenLater = new AtomicReference<>();
        Thread later = Thread.ofVirtual().name("vt-auth-check-2").start(ContextPropagator.wrap(
                () -> seenLater.set(CurrentUserHolder.get())));
        later.join(TimeUnit.SECONDS.toMillis(5));

        assertNull(seenLater.get(), "父线程无身份时后续包装任务不应读到任何身份");
        assertNull(CurrentUserHolder.get());
    }

    @Test
    void 父线程未设置身份时包装任务在工作线程读到null() throws Exception {
        CurrentUserHolder.clear();

        AtomicReference<AuthPrincipal> seenInTask = new AtomicReference<>();
        ThreadPoolExecutor pool = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>());
        try {
            pool.submit(ContextPropagator.wrap(() -> seenInTask.set(CurrentUserHolder.get())))
                    .get(5, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
            CurrentUserHolder.clear();
        }

        assertNull(seenInTask.get(), "父线程无身份时包装任务不应读到任何身份");
    }
}
