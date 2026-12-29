package pn.torn.goldeneye.torn.manager.torn;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import pn.torn.goldeneye.base.bot.Bot;
import pn.torn.goldeneye.base.bot.BotHttpReqParam;
import pn.torn.goldeneye.napcat.send.msg.GroupMsgHttpBuilder;
import pn.torn.goldeneye.napcat.send.msg.param.AtQqMsg;
import pn.torn.goldeneye.napcat.send.msg.param.QqMsgParam;
import pn.torn.goldeneye.napcat.send.msg.param.TextQqMsg;
import pn.torn.goldeneye.repository.model.setting.TornApiKeyDO;
import pn.torn.goldeneye.repository.model.setting.TornSettingFactionDO;
import pn.torn.goldeneye.torn.manager.setting.SysSettingManager;
import pn.torn.goldeneye.torn.manager.setting.TornSettingFactionManager;
import pn.torn.goldeneye.torn.manager.user.TornQqUserManager;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Torn Api Key安全提醒公共逻辑层
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.08.20
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TornApiKeySecurityNoticeManager {
    /**
     * 同一个Api Key安全提醒的冷却时间
     */
    private static final Duration NOTICE_COOLDOWN = Duration.ofHours(1);

    private final Bot bot;
    private final TornSettingFactionManager factionManager;
    private final TornQqUserManager qqUserManager;
    private final SysSettingManager sysSettingManager;
    private final ConcurrentHashMap<Long, Instant> lastNoticeTimeMap = new ConcurrentHashMap<>();

    /**
     * 当Torn API返回错误码5时，向Key所属帮派群提醒用户注意Api Key安全。
     * 同一个Key在1小时冷却期内只提醒一次。
     *
     * @param apiKey 触发错误的Api Key
     * @param uri    触发错误的请求地址
     */
    public void noticeApiKeySecurity(TornApiKeyDO apiKey, String uri) {
        Long cooldownKey = resolveCooldownKey(apiKey);
        if (isInCooldown(cooldownKey)) {
            log.info("Torn API返回错误码5，Api Key安全提醒处于1小时冷却期内，跳过本次提醒, uri: {}, Key ID: {}, QQ ID: {}",
                    uri, apiKey.getId(), apiKey.getQqId());
            return;
        }

        Long factionId = apiKey.getFactionId();
        if (factionId == null) {
            log.error("Torn API返回错误码5，无法确定Api Key所属帮派，无法提醒用户注意Api Key安全, uri: {}, Key ID: {}",
                    uri, apiKey.getId());
            return;
        }

        TornSettingFactionDO faction = factionManager.getIdMap().get(factionId);
        if (faction == null || faction.getGroupId() == null || faction.getGroupId() <= 0L) {
            log.error("Torn API返回错误码5，未找到帮派群配置，无法提醒用户注意Api Key安全, uri: {}, factionId: {}",
                    uri, factionId);
            return;
        }

        long groupId = faction.getGroupId();
        if (!isBotInGroup(groupId)) {
            log.error("Torn API返回错误码5，机器人未加入帮派群，无法提醒用户注意Api Key安全, uri: {}, factionId: {}, groupId: {}",
                    uri, factionId, groupId);
            return;
        }

        BotHttpReqParam param = new GroupMsgHttpBuilder()
                .setGroupId(groupId)
                .addMsg(buildNoticeMsg(apiKey))
                .build();
        recordNoticeTime(cooldownKey);
        ResponseEntity<String> response = bot.sendRequest(param, String.class);
        if (response == null || response.getBody() == null) {
            log.error("Torn API返回错误码5，帮派群消息发送失败，无法提醒用户注意Api Key安全, uri: {}, factionId: {}, groupId: {}",
                    uri, factionId, groupId);
            return;
        }

        log.info("已向帮派群提醒用户注意Torn Api Key安全, uri: {}, factionId: {}, groupId: {}",
                uri, factionId, groupId);
    }

    /**
     * 解析冷却去重使用的Key，优先Api Key主键，缺失时退化为QQ号。
     *
     * @param apiKey 触发错误的Api Key
     * @return 冷却Key，主键与QQ号均为空时返回null
     */
    private Long resolveCooldownKey(TornApiKeyDO apiKey) {
        if (apiKey.getId() != null) {
            return apiKey.getId();
        }
        return apiKey.getQqId();
    }

    /**
     * 判断指定Key是否仍处于1小时提醒冷却期内。
     *
     * @param cooldownKey 冷却Key
     * @return true表示处于冷却期内应跳过提醒
     */
    private boolean isInCooldown(Long cooldownKey) {
        if (cooldownKey == null) {
            return false;
        }
        Instant lastNoticeTime = lastNoticeTimeMap.get(cooldownKey);
        if (lastNoticeTime == null) {
            return false;
        }
        return Duration.between(lastNoticeTime, currentInstant()).compareTo(NOTICE_COOLDOWN) < 0;
    }

    /**
     * 记录指定Key本次提醒时间。
     *
     * @param cooldownKey 冷却Key
     */
    private void recordNoticeTime(Long cooldownKey) {
        if (cooldownKey != null) {
            lastNoticeTimeMap.put(cooldownKey, currentInstant());
        }
    }

    /**
     * 检查机器人是否已加入指定群聊。
     *
     * @param groupId 群聊ID
     * @return true表示机器人已在该群中
     */
    private boolean isBotInGroup(long groupId) {
        try {
            List<Long> memberIdList = qqUserManager.getGroupQqIdList(groupId);
            List<Long> botIdList = sysSettingManager.getBotId();
            return memberIdList.stream().anyMatch(botIdList::contains);
        } catch (Exception e) {
            log.error("检查机器人是否在帮派群时出错, groupId: {}", groupId, e);
            return false;
        }
    }

    /**
     * 构建群提醒消息，优先@对应的Key用户。
     *
     * @param apiKey 触发错误的Api Key
     * @return 群提醒消息段列表
     */
    private List<QqMsgParam<?>> buildNoticeMsg(TornApiKeyDO apiKey) {
        List<QqMsgParam<?>> msgList = new ArrayList<>();
        Long qqId = apiKey.getQqId();
        msgList.add(new AtQqMsg(qqId));
        msgList.add(new TextQqMsg(" 检测到Api请求过于频繁(1分钟内超过100次)，请检查Api Key是否泄露并注意安全。"));

        return msgList;
    }

    /**
     * 获取当前时间，供测试覆写时间源。
     *
     * @return 当前时间
     */
    protected Instant currentInstant() {
        return Instant.now();
    }
}
