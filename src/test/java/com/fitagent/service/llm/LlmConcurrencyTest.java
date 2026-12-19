package com.fitagent.service.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitagent.controller.ChatController;
import com.fitagent.mapper.MinioMapper;
import com.fitagent.service.chat.ChatApplicationService;
import com.fitagent.service.fitness.FitnessLlmService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.async.WebAsyncUtils;

import java.io.*;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.*;

class LlmConcurrencyTest {
    private static final String DELTA = "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}\n\n";
    private static final String DONE = "data: [DONE]\n\n";
    private final ObjectMapper json = new ObjectMapper();
    private final ExecutorService workers = Executors.newCachedThreadPool();
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicInteger active = new AtomicInteger();
    private final AtomicInteger peak = new AtomicInteger();
    private final CountDownLatch release = new CountDownLatch(1);
    private volatile String response = DELTA + DONE;
    private volatile int status = 200;
    private HttpServer server;
    private URI endpoint;

    /** 只绑定本机随机端口，允许模拟模型并行处理多个请求。 */
    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(workers);
        server.createContext("/", this::respond);
        server.start();
        endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    /** 解除阻塞并回收本地模拟服务和调用线程。 */
    @AfterEach
    void stop() {
        release.countDown();
        if (server != null) server.stop(0);
        workers.shutdownNow();
    }

    /** 在发送响应前统计同时到达上游的请求数。 */
    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            exchange.getRequestBody().readAllBytes();
            requests.incrementAndGet();
            peak.accumulateAndGet(active.incrementAndGet(), Math::max);
            try {
                if (!release.await(10, SECONDS)) return;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } finally {
                active.decrementAndGet();
            }
            byte[] bytes = response.getBytes(UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    /** 为每个场景创建独立的并发限制，禁用外部向量服务。 */
    private LlmService service(int capacity, int waitMs) {
        var config = new LlmConfig(endpoint, "test", "test", 2000, 10000, capacity, waitMs, 3, 1);
        return new LlmService(json, config, "", "", "", 2000, 10000);
    }

    /** 启动时拒绝非正数并发上限和等待时长。 */
    @Test
    void validatesConfiguration() {
        for (int invalid : List.of(-1, 0)) {
            assertThatIllegalArgumentException().isThrownBy(() -> service(invalid, 1));
            assertThatIllegalArgumentException().isThrownBy(() -> service(1, invalid));
        }
    }

    /** 同时发起流式聊天、记忆分类和视觉请求，先阻塞前五个，再放行等待者。 */
    @Test
    void mixedCallsWaitForOneSharedPool() throws Exception {
        var llm = service(5, 5000);
        var results = new ArrayList<Future<String>>();
        for (int i = 0; i < 5; i++) {
            results.add(workers.submit(() -> llm.chat("记忆", List.of())));
        }
        await().atMost(3, SECONDS).until(() -> active.get() == 5);
        var started = new CountDownLatch(2);
        var vision = workers.submit(() -> {
            started.countDown();
            return llm.vision("视频", List.of("AA=="));
        });
        var chat = workers.submit(() -> {
            started.countDown();
            try (var stream = llm.openStream(List.of())) {
                return stream.next();
            }
        });
        assertThat(started.await(3, SECONDS)).isTrue();
        assertThatExceptionOfType(TimeoutException.class).isThrownBy(() -> vision.get(100, MILLISECONDS));
        assertThatExceptionOfType(TimeoutException.class).isThrownBy(() -> chat.get(100, MILLISECONDS));
        assertThat(requests.get()).isEqualTo(5);
        release.countDown();
        results.add(vision);
        results.add(chat);
        for (var result : results) assertThat(result.get(5, SECONDS)).isEqualTo("ok");
        assertThat(requests.get()).isEqualTo(7);
        assertThat(peak.get()).isEqualTo(5);
    }

    /** 已打开的流持续占用名额，超时不会发出请求、增加名额或阻止规则回退。 */
    @Test
    void timeoutFallsBackWithoutReleasingAnotherStream() throws Exception {
        release.countDown();
        var llm = service(1, 50);
        try (var stream = llm.openStream(List.of())) {
            assertThat(stream.next()).isEqualTo("ok");
            assertThatThrownBy(() -> llm.vision("视频", List.of())).isInstanceOf(LlmBusyException.class);
            assertThat(llm.extractPreferences("我叫小康", Set.of())).containsEntry("姓名", "小康");
            assertThatThrownBy(() -> llm.chat("", List.of())).isInstanceOf(LlmBusyException.class);
            assertThat(requests.get()).isOne();
        }
        assertThat(llm.vision("视频", List.of())).isEqualTo("ok");
    }

    /** 等待线程被中断后保留中断标志，不越权释放其他请求的许可证。 */
    @Test
    void interruptedWaitDoesNotRelease() throws Exception {
        release.countDown();
        var llm = service(1, 1000);
        try (var stream = llm.openStream(List.of())) {
            var result = new FutureTask<>(() -> {
                assertThatThrownBy(() -> llm.chat("", List.of())).isInstanceOf(InterruptedIOException.class);
                return Thread.currentThread().isInterrupted();
            });
            var thread = Thread.ofPlatform().start(result);
            await().atMost(1, SECONDS).until(() -> thread.getState() == Thread.State.TIMED_WAITING);
            thread.interrupt();
            assertThat(result.get(2, SECONDS)).isTrue();
            assertThatThrownBy(() -> llm.openStream(List.of())).isInstanceOf(LlmBusyException.class);
            assertThat(requests.get()).isOne();
        }
        assertThat(llm.chat("", List.of())).isEqualTo("ok");
    }

    /** 每次视觉调用在结果校验前释放名额，格式重试必须重新申请。 */
    @Test
    void visionRetryAcquiresAgain() throws Exception {
        release.countDown();
        response = DELTA.replace("ok", "{}") + DONE;
        var llm = service(1, 100);
        var fitness = new FitnessLlmService(llm, json, mock(MinioMapper.class));
        var competing = new AtomicReference<ModelStream>();
        try {
            assertThatThrownBy(() -> fitness.ask("review", "", List.of(), result -> {
                try {
                    competing.set(llm.openStream(List.of()));
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
                return false;
            })).isInstanceOf(LlmBusyException.class);
            assertThat(competing.get()).isNotNull();
            assertThat(requests.get()).isEqualTo(2);
        } finally {
            if (competing.get() != null) competing.get().close();
        }
    }

    /** 正常完成时，归档回调可以立即使用刚释放的唯一名额。 */
    @Test
    void releasesBeforeArchiving() throws Exception {
        release.countDown();
        var llm = service(1, 50);
        var chat = mock(ChatApplicationService.class);
        var controller = new ChatController(json, llm, chat, mock(AiRateLimitService.class));
        var request = new MockHttpServletRequest();
        request.getSession().setAttribute("userId", 1L);
        var input = json.createObjectNode().put("message", "你好");
        doAnswer(call -> {
            assertThat(llm.chat("记忆", List.of())).isEqualTo("ok");
            return null;
        }).when(chat).complete("你好", "ok");
        var output = new ByteArrayOutputStream();
        controller.stream(input, request).getBody().writeTo(output);
        assertThat(output.toString(UTF_8)).contains("event: done").doesNotContain("event: error");
        assertThat(requests.get()).isEqualTo(2);
    }

    /** 多个线程重复关闭同一条流后，仍然只能建立一条新连接。 */
    @Test
    void closeIsIdempotent() throws Exception {
        release.countDown();
        var llm = service(1, 50);
        var stream = llm.openStream(List.of());
        Callable<Void> close = () -> {
            stream.close();
            return null;
        };
        for (var task : workers.invokeAll(Collections.nCopies(8, close))) task.get();
        try (var next = llm.openStream(List.of())) {
            assertThatThrownBy(() -> llm.openStream(List.of())).isInstanceOf(LlmBusyException.class);
        }
    }

    /** 上游拒绝、流中断和无法建立连接后，下一次调用仍可尝试连接。 */
    @Test
    void failedConnectionsAndBrokenStreamsReturnPermit() throws Exception {
        release.countDown();
        var llm = service(1, 50);
        status = 503;
        assertThatIOException().isThrownBy(() -> llm.openStream(List.of()));
        status = 200;
        response = DELTA;
        assertThatExceptionOfType(LlmProviderException.class).isThrownBy(() -> llm.vision("视频", List.of()))
                .withCauseInstanceOf(EOFException.class);
        response = DELTA + DONE;
        assertThat(llm.chat("", List.of())).isEqualTo("ok");
        server.stop(0);
        server = null;
        for (int i = 0; i < 2; i++) assertThatIOException().isThrownBy(() -> llm.openStream(List.of()));
    }

    /** 首段为空、客户端断开及异步任务未执行时均归还许可证，不归档残缺回答。 */
    @Test
    void chatCleansUpAbortedResponses() throws Exception {
        release.countDown();
        var llm = service(1, 50);
        var chat = mock(ChatApplicationService.class);
        var controller = new ChatController(json, llm, chat, mock(AiRateLimitService.class));
        var request = new MockHttpServletRequest();
        request.getSession().setAttribute("userId", 1L);
        var input = json.createObjectNode().put("message", "你好");
        response = DONE;
        assertThatThrownBy(() -> controller.stream(input, request)).hasMessageContaining("已重试 3 次仍失败");
        response = DELTA + DONE;
        var body = controller.stream(input, request).getBody();
        var disconnected = OutputStream.nullOutputStream();
        disconnected.close();
        assertThatIOException().isThrownBy(() -> body.writeTo(disconnected));
        controller.stream(input, request);
        var cleanup = WebAsyncUtils.getAsyncManager(request).getCallableInterceptor(ModelStream.class);
        cleanup.afterCompletion(null, () -> null);
        verify(chat, never()).complete(anyString(), anyString());
        assertThat(llm.chat("", List.of())).isEqualTo("ok");
    }
}
