package pn.torn.goldeneye.torn.manager.vip;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;
import pn.torn.goldeneye.base.bot.Bot;
import pn.torn.goldeneye.configuration.property.ProjectProperty;
import pn.torn.goldeneye.constants.bot.BotConstants;
import pn.torn.goldeneye.constants.bot.enums.VipNoticeTypeEnum;
import pn.torn.goldeneye.constants.torn.SettingConstants;
import pn.torn.goldeneye.napcat.send.msg.GroupMsgHttpBuilder;
import pn.torn.goldeneye.napcat.send.msg.param.AtQqMsg;
import pn.torn.goldeneye.napcat.send.msg.param.TextQqMsg;
import pn.torn.goldeneye.repository.dao.vip.VipNoticeConfigDAO;
import pn.torn.goldeneye.repository.dao.vip.VipNoticeStateDAO;
import pn.torn.goldeneye.repository.dao.vip.VipSubscribeDAO;
import pn.torn.goldeneye.repository.model.vip.VipNoticeConfigDO;
import pn.torn.goldeneye.repository.model.vip.VipNoticeStateDO;
import pn.torn.goldeneye.repository.model.vip.VipSubscribeDO;
import pn.torn.goldeneye.torn.manager.setting.SysSettingManager;
import pn.torn.goldeneye.torn.manager.user.TornQqUserManager;
import pn.torn.goldeneye.torn.manager.vip.notice.VipNoticeChecker;
import pn.torn.goldeneye.utils.DateTimeUtils;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

/**
 * VIP提醒公共逻辑层
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.02.12
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class VipNoticeManager {
    /**
     * 免打扰开始小时（含）
     */
    private static final int QUIET_HOUR_START = 0;
    /**
     * 免打扰结束小时（不含）
     */
    private static final int QUIET_HOUR_END = 6;
    /**
     * 多条提醒消息之间的最小发送间隔（毫秒）
     */
    private static final long MIN_NOTICE_SEND_INTERVAL_MILLIS = 2000L;
    /**
     * 多条提醒消息之间的最大发送间隔（毫秒）
     */
    private static final long MAX_NOTICE_SEND_INTERVAL_MILLIS = 4000L;

    private final ThreadPoolTaskExecutor virtualThreadExecutor;
    private final Bot bot;
    private final List<VipNoticeChecker> checkerList;
    private final TornQqUserManager qqUserManager;
    private final SysSettingManager sysSettingManager;
    private final VipSubscribeDAO subscribeDao;
    private final VipNoticeConfigDAO noticeConfigDao;
    private final VipNoticeStateDAO noticeStateDao;
    private final ProjectProperty projectProperty;

    /**
     * 开始执行提醒任务。
     */
    @Scheduled(cron = "10 */5 * * * ?", zone = "Asia/Shanghai")
    public void notice() {
        String isNotice = sysSettingManager.getSettingValue(SettingConstants.KEY_VIP_NOTICE);
        if (!"true".equalsIgnoreCase(isNotice) || !BotConstants.ENV_PROD.equals(projectProperty.getEnv())) {
            return;
        }
        LocalDateTime now = currentDateTime();
        int hour = now.getHour();
        int minute = now.getMinute();
        // 静默时段（0:00-5:59）完全静默，不做任何提醒
        if (hour >= QUIET_HOUR_START && hour < QUIET_HOUR_END) {
            return;
        }
        // 8:00 跳过本次提醒, 因为Api Key还未更新
        if (hour == 8 && minute == 0) {
            return;
        }

        List<VipSubscribeDO> vipList = subscribeDao.lambdaQuery().ge(VipSubscribeDO::getEndDate, now.toLocalDate()).list();
        if (CollectionUtils.isEmpty(vipList)) {
            return;
        }

        Map<String, Set<Long>> resultMap = new ConcurrentHashMap<>();
        processUserMsg(vipList, now, resultMap);
        sendNoticeMsgs(resultMap);
    }

    /**
     * 单轮只查询一次群成员列表，按消息逐条发送并在多条消息之间随机等待。
     *
     * @param resultMap Key为消息内容, Value为该消息类型下需要提醒的QQ号
     */
    private void sendNoticeMsgs(Map<String, Set<Long>> resultMap) {
        if (resultMap.isEmpty()) {
            return;
        }
        Set<Long> qqIdSet = new HashSet<>(qqUserManager.getGroupQqIdList(projectProperty.getVipNoticeGroupId()));
        if (CollectionUtils.isEmpty(qqIdSet)) {
            return;
        }

        boolean previousSent = false;
        for (Map.Entry<String, Set<Long>> entry : resultMap.entrySet()) {
            if (previousSent && !waitBeforeNextNotice()) {
                return;
            }
            previousSent = sendNoticeMsg(entry.getKey(), List.copyOf(entry.getValue()), qqIdSet);
        }
    }

    /**
     * 在两条提醒消息之间等待随机时间。
     *
     * @return true表示等待完成可以继续发送，false表示线程被中断需中止剩余发送
     */
    boolean waitBeforeNextNotice() {
        long delayMillis = ThreadLocalRandom.current().nextLong(
                MIN_NOTICE_SEND_INTERVAL_MILLIS, MAX_NOTICE_SEND_INTERVAL_MILLIS + 1);
        try {
            Thread.sleep(delayMillis);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("VIP提醒发送间隔等待被中断，中止剩余消息发送");
            return false;
        }
    }

    /**
     * 处理用户的通知消息。
     *
     * @param vipList   有效VIP订阅列表
     * @param checkTime 本次检查时间
     * @param msgMap    消息内容到需要提醒QQ号的映射
     */
    private void processUserMsg(List<VipSubscribeDO> vipList, LocalDateTime checkTime,
                                Map<String, Set<Long>> msgMap) {
        List<Long> userIdList = vipList.stream().map(VipSubscribeDO::getUserId).distinct().toList();
        List<VipNoticeConfigDO> configList = noticeConfigDao.lambdaQuery()
                .in(VipNoticeConfigDO::getUserId, userIdList)
                .list();
        List<VipNoticeStateDO> stateList = noticeStateDao.lambdaQuery()
                .in(VipNoticeStateDO::getUserId, userIdList)
                .list();
        Map<Long, Map<Integer, List<VipNoticeStateDO>>> stateGroupMap = stateList.stream()
                .collect(Collectors.groupingBy(VipNoticeStateDO::getUserId,
                        Collectors.groupingBy(VipNoticeStateDO::getNoticeType)));
        List<CompletableFuture<Void>> futureList = configList.stream()
                .map(config -> CompletableFuture.runAsync(() -> {
                    try {
                        checkAndBuildMsg(config, stateGroupMap, checkTime, msgMap);
                    } catch (Exception e) {
                        log.error("处理VIP提醒失败, userId={}", config.getUserId(), e);
                    }
                }, virtualThreadExecutor))
                .toList();
        CompletableFuture.allOf(futureList.toArray(new CompletableFuture[0])).join();
    }

    /**
     * 检查并构建用户的提醒信息。
     *
     * @param config        用户VIP提醒配置
     * @param stateGroupMap 按用户和提醒类型分组的提醒状态
     * @param checkTime     本次检查时间
     * @param msgMap        Key为消息内容, Value为该消息类型下需要提醒的用户QQ号
     */
    private void checkAndBuildMsg(VipNoticeConfigDO config, Map<Long, Map<Integer, List<VipNoticeStateDO>>> stateGroupMap,
                                  LocalDateTime checkTime, Map<String, Set<Long>> msgMap) {
        Map<Integer, List<VipNoticeStateDO>> userStateMap = stateGroupMap.getOrDefault(config.getUserId(), Map.of());
        for (VipNoticeChecker checker : checkerList) {
            List<VipNoticeTypeEnum> type = checker.getType();
            // 跳过禁用的类型
            if (!config.isEnabled(type)) {
                continue;
            }

            List<VipNoticeStateDO> checkTypeList = type.stream()
                    .map(VipNoticeTypeEnum::getBit)
                    .map(userStateMap::get)
                    .filter(Objects::nonNull)
                    .flatMap(List::stream)
                    .toList();
            List<String> messages = checker.checkAndUpdate(config, checkTypeList, checkTime);
            for (String msg : messages) {
                msgMap.computeIfAbsent(msg, k -> ConcurrentHashMap.newKeySet()).add(config.getQqId());
            }
        }
    }

    /**
     * 发送单条通知消息。
     *
     * @param msgText      消息文本
     * @param noticeIdList 需要提醒的QQ号列表
     * @param qqIdSet      当前在VIP提醒群内的QQ号集合
     * @return true表示已实际发送，false表示无有效接收人未发送
     */
    private boolean sendNoticeMsg(String msgText, List<Long> noticeIdList, Set<Long> qqIdSet) {
        if (CollectionUtils.isEmpty(noticeIdList)) {
            return false;
        }

        List<Long> existsQqIdList = noticeIdList.stream().filter(qqIdSet::contains).toList();
        if (CollectionUtils.isEmpty(existsQqIdList)) {
            return false;
        }

        GroupMsgHttpBuilder builder = new GroupMsgHttpBuilder()
                .setGroupId(projectProperty.getVipNoticeGroupId())
                .addMsg(new TextQqMsg(msgText));
        existsQqIdList.forEach(i -> builder.addMsg(new TextQqMsg("\n")).addMsg(new AtQqMsg(i)));
        bot.sendRequest(builder.build(), String.class);
        return true;
    }

    /**
     * 获取当前东八区时间，供测试覆写时间源。
     *
     * @return 当前东八区时间
     */
    protected LocalDateTime currentDateTime() {
        return LocalDateTime.now(DateTimeUtils.DEFAULT_ZONE);
    }
}
