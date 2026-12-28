package pn.torn.goldeneye.configuration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.ReactorClientHttpRequestFactory;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.test.util.ReflectionTestUtils;
import pn.torn.goldeneye.base.bot.Bot;
import pn.torn.goldeneye.base.bot.BotHttpReqParam;
import pn.torn.goldeneye.configuration.property.ProjectProperty;
import pn.torn.goldeneye.configuration.property.larksuite.LarkSuiteProperty;
import pn.torn.goldeneye.constants.bot.BotConstants;
import pn.torn.goldeneye.torn.manager.setting.TornSettingFactionManager;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/**
 * Bot HTTP 配置接线测试。
 * <p>
 * 覆盖两个生产风险点,且不发起任何外网请求:
 * <ul>
 *   <li>{@link CommonConfiguration#botHttpRequestFactory()} 必须产出显式声明连接与读取超时的专用工厂,
 *       并与 Torn API 工厂相互独立,避免两个 {@code ClientHttpRequestFactory} Bean 冲突</li>
 *   <li>{@link BotImpl} 必须真正使用容器注入的请求工厂发送请求,而不是回落到无超时的默认工厂</li>
 * </ul>
 * 单次尝试的等待上限是本类断言的对象:对端接受连接后不再返回数据时,读取超时到点即失败。
 *
 * @author Bai
 * @version 1.9.10
 * @since 2026.12.10
 */
@DisplayName("Bot HTTP 超时配置测试")
class BotHttpConfigTest {
    /**
     * 测试用请求地址前缀。
     */
    private static final String SERVER_ADDR = "127.0.0.1";
    /**
     * 测试用请求端口。
     */
    private static final String SERVER_PORT = "3999";
    /**
     * 测试用访问令牌。
     */
    private static final String SERVER_TOKEN = "test-token";
    /**
     * 测试用请求路径。
     */
    private static final String REQUEST_URI = "/send_group_msg";
    /**
     * 测试用固定响应正文。
     */
    private static final String RESPONSE_BODY = "{\"status\":\"ok\",\"retcode\":0}";

    @Test
    @DisplayName("Bot请求工厂_显式声明连接与读取超时且与Torn工厂相互独立")
    void botHttpRequestFactory_declaresExplicitTimeouts() {
        CommonConfiguration configuration = configuration();
        ClientHttpRequestFactory botFactory = configuration.botHttpRequestFactory();

        assertInstanceOf(ReactorClientHttpRequestFactory.class, botFactory, "Bot必须复用响应式请求工厂范式");
        assertEquals(BotConstants.HTTP_CONNECT_TIMEOUT_MS,
                ReflectionTestUtils.getField(botFactory, "connectTimeout"), "必须显式配置连接超时");
        assertEquals(Duration.ofMillis(BotConstants.HTTP_READ_TIMEOUT_MS),
                ReflectionTestUtils.getField(botFactory, "readTimeout"), "必须显式配置读取超时");
        assertNotSame(configuration.tornHttpRequestFactory(), botFactory,
                "Bot与Torn API必须各自持有独立请求工厂Bean,避免注入冲突");
    }

    @Test
    @DisplayName("BotImpl_使用注入的请求工厂发送请求")
    void botImpl_usesInjectedRequestFactory() {
        RecordingRequestFactory requestFactory = new RecordingRequestFactory();
        Bot bot = new BotImpl(SERVER_ADDR, SERVER_PORT, SERVER_TOKEN,
                mock(TornSettingFactionManager.class), requestFactory);

        ResponseEntity<String> response = bot.sendRequest(new TestBotHttpReqParam(), String.class);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(RESPONSE_BODY, response.getBody());
        assertEquals(List.of(URI.create("http://" + SERVER_ADDR + ":" + SERVER_PORT + REQUEST_URI)),
                requestFactory.getRequestedUris(), "BotImpl必须使用注入的请求工厂发起请求");
    }

    /**
     * 构造只含Mock协作对象的通用配置,用于验证请求工厂Bean。
     *
     * @return 通用配置
     */
    private CommonConfiguration configuration() {
        return new CommonConfiguration(mock(TornApiKeyConfig.class), mock(TornSettingFactionManager.class),
                mock(ProjectProperty.class), mock(LarkSuiteProperty.class));
    }

    /**
     * 记录请求创建事实并返回固定响应的请求工厂。
     * <p>
     * 替身只在本进程内返回内存响应,不建立任何网络连接,因此本测试不会向外部发送请求。
     */
    private static final class RecordingRequestFactory implements ClientHttpRequestFactory {
        /**
         * 已创建的请求地址。
         */
        private final List<URI> requestedUris = new ArrayList<>();

        /**
         * 返回已创建的请求地址。
         *
         * @return 请求地址列表
         */
        private List<URI> getRequestedUris() {
            return requestedUris;
        }

        /**
         * 创建内存请求替身并返回固定响应。
         *
         * @param uri        请求地址
         * @param httpMethod 请求方法
         * @return 内存请求替身
         */
        @Override
        public ClientHttpRequest createRequest(URI uri, HttpMethod httpMethod) {
            requestedUris.add(uri);
            MockClientHttpRequest request = new MockClientHttpRequest(httpMethod, uri);
            request.setResponse(new MockClientHttpResponse(
                    RESPONSE_BODY.getBytes(StandardCharsets.UTF_8), HttpStatus.OK));
            return request;
        }
    }

    /**
     * 测试用Bot请求参数:固定POST与固定路径,不携带请求体。
     */
    private static final class TestBotHttpReqParam implements BotHttpReqParam {
        /**
         * 返回请求方法。
         *
         * @return POST
         */
        @Override
        public HttpMethod method() {
            return HttpMethod.POST;
        }

        /**
         * 返回请求路径。
         *
         * @return 请求路径
         */
        @Override
        public String uri() {
            return REQUEST_URI;
        }
    }
}
