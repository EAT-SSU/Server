package ssu.eatssu.domain.review.infrastructure;

import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import ssu.eatssu.domain.user.entity.Language;
import ssu.eatssu.global.handler.response.BaseException;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static ssu.eatssu.global.handler.response.BaseResponseStatus.TRANSLATION_TIMEOUT;

class DeepLConfigTest {

    private static final int POOL_SIZE = 15;

    private final DeepLConfig config = new DeepLConfig();
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final CountDownLatch serverRelease = new CountDownLatch(1);
    private final ExecutorService serverExecutor = Executors.newCachedThreadPool();
    private final ExecutorService clientExecutor = Executors.newCachedThreadPool();
    private HttpServer unresponsiveServer;
    private PoolingHttpClientConnectionManager connectionManager;
    private DeepLTranslationClient client;

    @BeforeEach
    void setUp() throws IOException {
        unresponsiveServer = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        unresponsiveServer.setExecutor(serverExecutor);
        unresponsiveServer.createContext("/v2/translate", exchange -> {
            try {
                serverRelease.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        unresponsiveServer.start();

        connectionManager = config.deeplConnectionManager();
        config.deeplConnectionPoolMetrics(connectionManager).bindTo(meterRegistry);
        Counter timeoutCounter = config.deeplConnectionTimeoutCounter(meterRegistry);
        client = new DeepLTranslationClient(config.deeplRestTemplate(connectionManager), timeoutCounter);
        ReflectionTestUtils.setField(client, "apiKey", "test-key");
        ReflectionTestUtils.setField(client, "baseUrl",
                                     "http://localhost:" + unresponsiveServer.getAddress().getPort());
    }

    @AfterEach
    void tearDown() {
        serverRelease.countDown();
        unresponsiveServer.stop(0);
        serverExecutor.shutdownNow();
        clientExecutor.shutdownNow();
        connectionManager.close();
    }

    @Test
    void timesOutWhenDeepLDoesNotRespond() throws Exception {
        long startedAt = System.nanoTime();

        BaseException exception = requestTranslation().get(8, TimeUnit.SECONDS);

        assertThat(exception.getStatus()).isEqualTo(TRANSLATION_TIMEOUT);
        assertThat(Duration.ofNanos(System.nanoTime() - startedAt)).isGreaterThan(Duration.ofMillis(2500));
        assertThat(gauge("deepl.connections.active")).isZero();
        assertThat(meterRegistry.get("deepl.connections.timeout").counter().count()).isZero();
    }

    @Test
    void exposesPoolUsageWhenPoolIsExhausted() throws Exception {
        List<CompletableFuture<BaseException>> results = new ArrayList<>();
        for (int i = 0; i < POOL_SIZE + 1; i++) {
            results.add(requestTranslation());
        }

        waitUntil(() -> gauge("deepl.connections.active") == POOL_SIZE
                && gauge("deepl.connections.pending") == 1);
        assertThat(gauge("deepl.connections.max")).isEqualTo(POOL_SIZE);

        for (CompletableFuture<BaseException> result : results) {
            result.get(10, TimeUnit.SECONDS);
        }
        assertThat(gauge("deepl.connections.active")).isZero();
        assertThat(gauge("deepl.connections.pending")).isZero();
    }

    private CompletableFuture<BaseException> requestTranslation() {
        return CompletableFuture.supplyAsync(
                () -> catchThrowableOfType(() -> client.translate("안녕", Language.EN), BaseException.class),
                clientExecutor);
    }

    private void waitUntil(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }

    private double gauge(String name) {
        return meterRegistry.get(name).gauge().value();
    }
}
