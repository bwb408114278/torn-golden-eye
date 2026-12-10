package pn.torn.goldeneye.configuration;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import pn.torn.goldeneye.base.bot.Bot;
import pn.torn.goldeneye.base.bot.BotHttpReqParam;
import pn.torn.goldeneye.napcat.send.msg.GroupMsgReqParam;
import pn.torn.goldeneye.repository.model.setting.TornSettingFactionDO;
import pn.torn.goldeneye.torn.manager.setting.TornSettingFactionManager;

/**
 * 机器人类
 *
 * @author Bai
 * @version 1.9.10
 * @since 2025.06.22
 */
@Slf4j
class BotImpl implements Bot {
    /**
     * Web请求
     */
    private final RestClient restClient;
    /**
     * 系统设置
     */
    private final TornSettingFactionManager factionManager;

    /**
     * 构造机器人实现。
     * <p>
     * 请求工厂由容器注入专用Bean,显式声明连接与响应读取超时:外部依赖(NapCat或其上游)接受连接后
     * 不再返回数据时,读取超时到点即失败,发送链按可重发状态回写而不是无限期阻塞轮次线程。
     *
     * @param serverAddr     机器人服务地址
     * @param serverPort     机器人HTTP端口
     * @param serverToken    机器人访问令牌
     * @param factionManager 系统设置管理器
     * @param requestFactory Bot专用HTTP请求工厂
     */
    public BotImpl(String serverAddr, String serverPort, String serverToken,
                   TornSettingFactionManager factionManager, ClientHttpRequestFactory requestFactory) {
        this.restClient = RestClient.builder()
                .requestFactory(requestFactory)
                .baseUrl("http://" + serverAddr + ":" + serverPort)
                .defaultHeader(HttpHeaders.AUTHORIZATION, serverToken)
                .defaultHeader(HttpHeaders.CONTENT_TYPE, "application/json")
                .defaultHeader(HttpHeaders.ACCEPT, "application/json")
                .build();
        this.factionManager = factionManager;
    }

    @Override
    public <T> ResponseEntity<T> sendRequest(BotHttpReqParam param, Class<T> responseType) {
        try {
            if (param.body() instanceof GroupMsgReqParam msg) {
                TornSettingFactionDO faction = factionManager.getGroupIdMap().get(msg.getGroupId());
                if (faction != null && faction.getMsgBlock()) {
                    return null;
                }
            }

            RestClient.RequestBodySpec request = this.restClient
                    .method(param.method())
                    .uri(param.uri());

            if (param.body() != null) {
                request.body(param.body());
            }

            return request.retrieve().toEntity(responseType);
        } catch (Exception e) {
            log.error("发送Http Bot消息出错, 消息内容{}", param.toString(), e);
            return null;
        }
    }
}