package pn.torn.goldeneye.configuration;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.ReactorClientHttpRequestFactory;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import pn.torn.goldeneye.base.bot.Bot;
import pn.torn.goldeneye.base.larksuite.LarkSuiteApi;
import pn.torn.goldeneye.base.torn.TornApi;
import pn.torn.goldeneye.configuration.property.ProjectProperty;
import pn.torn.goldeneye.configuration.property.larksuite.LarkSuiteProperty;
import pn.torn.goldeneye.configuration.ratelimit.TornApiRateLimiter;
import pn.torn.goldeneye.constants.bot.BotConstants;
import pn.torn.goldeneye.constants.torn.TornConstants;
import pn.torn.goldeneye.torn.manager.setting.TornSettingFactionManager;
import pn.torn.goldeneye.torn.manager.torn.TornApiKeySecurityNoticeManager;
import pn.torn.goldeneye.utils.DateTimeUtils;

import java.time.Clock;
import java.time.Duration;

/**
 * 通用配置类
 *
 * @author Bai
 * @version 1.10.0
 * @since 2025.07.10
 */
@Configuration
@RequiredArgsConstructor
public class CommonConfiguration {
    @Value("${bot.server.addr}")
    private String serverAddr;
    @Value("${bot.server.port.http}")
    private String serverHttpPort;
    @Value("${bot.server.token}")
    private String serverToken;
    private final TornApiKeyConfig apiKeyConfig;
    private final TornSettingFactionManager factionManager;
    private final ProjectProperty projectProperty;
    private final LarkSuiteProperty larkSuiteProperty;

    /**
     * 构建机器人实现。
     *
     * @param botHttpRequestFactory Bot专用请求工厂(显式连接与读取超时)
     * @return 机器人实现
     */
    @Bean
    public Bot buildHttpBot(@Qualifier("botHttpRequestFactory") ClientHttpRequestFactory botHttpRequestFactory) {
        return new BotImpl(serverAddr, serverHttpPort, serverToken, factionManager, botHttpRequestFactory);
    }

    @Bean
    public TornApi buildTornApi(TornApiKeySecurityNoticeManager apiKeySecurityNoticeManager,
                                TornApiRateLimiter rateLimiter,
                                @Qualifier("tornHttpRequestFactory")
                                ClientHttpRequestFactory tornHttpRequestFactory) {
        return new TornApiImpl(this.apiKeyConfig, apiKeySecurityNoticeManager, tornHttpRequestFactory,
                Thread::sleep, rateLimiter);
    }

    /**
     * Torn API 专用请求工厂：显式声明连接与响应读取超时，避免外部依赖故障时单次尝试无限等待。
     * <p>
     * 读取超时是本次故障形态下的有效闸门：对端接受连接后不再返回任何数据时，读取超时到点即抛出
     * ReadTimeoutException。该类型实现 {@link org.springframework.context.SmartLifecycle}，必须作为
     * 容器Bean由Spring驱动start/stop；禁止在业务类内手工构造。两个版本的RestClient共用同一实例，
     * 保证超时口径与连接池只有一份。
     *
     * @return Torn API 专用请求工厂
     */
    @Bean
    public ClientHttpRequestFactory tornHttpRequestFactory() {
        ReactorClientHttpRequestFactory factory = new ReactorClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(TornConstants.HTTP_CONNECT_TIMEOUT_MS));
        factory.setReadTimeout(Duration.ofMillis(TornConstants.HTTP_READ_TIMEOUT_MS));
        return factory;
    }

    /**
     * Bot 专用请求工厂:显式声明连接与响应读取超时,避免 NapCat 或其中转上游故障时单次发送无限等待。
     * <p>
     * 与 {@link #tornHttpRequestFactory()} 同范式:该类型实现
     * {@link org.springframework.context.SmartLifecycle},必须作为容器Bean由Spring驱动start/stop,
     * 禁止在业务类内手工构造。发送等待失败受读取超时约束,发送链按可重发状态回写。
     *
     * @return Bot 专用请求工厂
     */
    @Bean
    public ClientHttpRequestFactory botHttpRequestFactory() {
        ReactorClientHttpRequestFactory factory = new ReactorClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(BotConstants.HTTP_CONNECT_TIMEOUT_MS));
        factory.setReadTimeout(Duration.ofMillis(BotConstants.HTTP_READ_TIMEOUT_MS));
        return factory;
    }

    @Bean
    public LarkSuiteApi buildLarkSuiteApi() {
        return new LarkSuiteApiImpl(projectProperty, larkSuiteProperty);
    }

    /**
     * 构建全局默认业务时钟，固定使用东八区（Asia/Shanghai）。
     * <p>
     * 业务时间统一从该时钟获取，单元测试可通过 {@code Clock.fixed(...)} 替换以固定当前时间。
     *
     * @return 东八区系统时钟
     */
    @Bean
    public Clock systemClock() {
        return Clock.system(DateTimeUtils.DEFAULT_ZONE);
    }

    @Bean
    public ThreadPoolTaskExecutor virtualThreadExecutor() {
        ThreadPoolTaskExecutor virtualThreadExecutor = new ThreadPoolTaskExecutor();
        virtualThreadExecutor.setThreadFactory(Thread.ofVirtual().name("virtual-", 0).factory());
        virtualThreadExecutor.setCorePoolSize(32);
        virtualThreadExecutor.setMaxPoolSize(256);
        virtualThreadExecutor.initialize();
        return virtualThreadExecutor;
    }
}