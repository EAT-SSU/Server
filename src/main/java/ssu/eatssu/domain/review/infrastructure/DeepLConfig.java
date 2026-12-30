package ssu.eatssu.domain.review.infrastructure;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.io.SocketConfig;
import org.apache.hc.core5.util.Timeout;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

@Configuration
public class DeepLConfig {

    private static final int MAX_CONN_PER_ROUTE = 15;
    private static final int MAX_CONN_TOTAL = 15;
    private static final int CONNECT_TIMEOUT_MS = 2000;
    private static final int CONNECTION_REQUEST_TIMEOUT_MS = 3000;
    private static final int READ_TIMEOUT_MS = 3000;

    @Bean
    public PoolingHttpClientConnectionManager deeplConnectionManager() {
        SocketConfig socketConfig = SocketConfig.custom()
                                                .setSoTimeout(Timeout.ofMilliseconds(READ_TIMEOUT_MS))
                                                .build();
        return PoolingHttpClientConnectionManagerBuilder.create()
                                                        .setMaxConnPerRoute(MAX_CONN_PER_ROUTE)
                                                        .setMaxConnTotal(MAX_CONN_TOTAL)
                                                        .setDefaultSocketConfig(socketConfig)
                                                        .build();
    }

    @Bean
    public RestTemplate deeplRestTemplate(PoolingHttpClientConnectionManager deeplConnectionManager) {
        CloseableHttpClient client = HttpClientBuilder.create()
                                                        .setConnectionManager(deeplConnectionManager)
                                                        .build();

        HttpComponentsClientHttpRequestFactory factory = new HttpComponentsClientHttpRequestFactory(client);
        factory.setConnectTimeout(CONNECT_TIMEOUT_MS);
        factory.setConnectionRequestTimeout(CONNECTION_REQUEST_TIMEOUT_MS);
        return new RestTemplate(factory);
    }

    @Bean
    public MeterBinder deeplConnectionPoolMetrics(PoolingHttpClientConnectionManager deeplConnectionManager) {
        return registry -> {
            Gauge.builder("deepl.connections.active", deeplConnectionManager,
                          manager -> manager.getTotalStats().getLeased())
                 .description("DeepL 커넥션 풀에서 사용 중인 커넥션 수")
                 .register(registry);
            Gauge.builder("deepl.connections.pending", deeplConnectionManager,
                          manager -> manager.getTotalStats().getPending())
                 .description("DeepL 커넥션을 기다리는 요청 수")
                 .register(registry);
            Gauge.builder("deepl.connections.max", deeplConnectionManager,
                          manager -> manager.getTotalStats().getMax())
                 .description("DeepL 커넥션 풀 최대 크기")
                 .register(registry);
        };
    }

    @Bean
    public Counter deeplConnectionTimeoutCounter(MeterRegistry meterRegistry) {
        return Counter.builder("deepl.connections.timeout")
                      .description("DeepL 커넥션 풀 대기 시간 초과 횟수")
                      .register(meterRegistry);
    }
}
