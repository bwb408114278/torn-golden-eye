package pn.torn.goldeneye.torn.manager.vip;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;
import pn.torn.goldeneye.base.bot.Bot;
import pn.torn.goldeneye.base.bot.BotHttpReqParam;
import pn.torn.goldeneye.base.exception.BizException;
import pn.torn.goldeneye.base.torn.TornApi;
import pn.torn.goldeneye.configuration.property.ProjectProperty;
import pn.torn.goldeneye.constants.bot.BotConstants;
import pn.torn.goldeneye.constants.torn.SettingConstants;
import pn.torn.goldeneye.constants.torn.TornConstants;
import pn.torn.goldeneye.constants.torn.enums.user.TornUserLogTypeEnum;
import pn.torn.goldeneye.napcat.receive.apply.GroupSysMsgJoinRec;
import pn.torn.goldeneye.napcat.receive.apply.GroupSysMsgRec;
import pn.torn.goldeneye.napcat.receive.event.QqGroupMemberNoticeEvent;
import pn.torn.goldeneye.napcat.receive.event.QqGroupRequestEvent;
import pn.torn.goldeneye.napcat.send.AuditJoinGroupReqParam;
import pn.torn.goldeneye.napcat.send.GroupSysMsgReqParam;
import pn.torn.goldeneye.napcat.send.KickGroupMemberReqParam;
import pn.torn.goldeneye.napcat.send.msg.GroupMsgHttpBuilder;
import pn.torn.goldeneye.napcat.send.msg.param.AtQqMsg;
import pn.torn.goldeneye.napcat.send.msg.param.TextQqMsg;
import pn.torn.goldeneye.repository.dao.setting.SysSettingDAO;
import pn.torn.goldeneye.repository.dao.vip.VipPayRecordDAO;
import pn.torn.goldeneye.repository.dao.vip.VipSubscribeDAO;
import pn.torn.goldeneye.repository.model.setting.TornApiKeyDO;
import pn.torn.goldeneye.repository.model.user.TornUserDO;
import pn.torn.goldeneye.repository.model.vip.VipPayRecordDO;
import pn.torn.goldeneye.repository.model.vip.VipSubscribeDO;
import pn.torn.goldeneye.torn.manager.user.TornQqUserManager;
import pn.torn.goldeneye.torn.manager.user.TornUserManager;
import pn.torn.goldeneye.torn.model.user.log.TornUserLogDTO;
import pn.torn.goldeneye.torn.model.user.log.TornUserLogVO;
import pn.torn.goldeneye.utils.DateTimeUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

/**
 * VIP订阅公共逻辑层
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.01.29
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class VipSubscribeManager {
    /**
     * 事件按需同步支付记录的防抖窗口（毫秒）
     */
    private static final long SYNC_THROTTLE_MILLIS = 15_000L;

    private final Bot bot;
    private final TornApi tornApi;
    private final TornUserManager userManager;
    private final TornQqUserManager qqUserManager;
    private final VipSubscribeDAO subscribeDao;
    private final VipPayRecordDAO payRecordDao;
    private final SysSettingDAO settingDao;
    private final ProjectProperty projectProperty;
    private final ReentrantLock syncLock = new ReentrantLock();
    private volatile long lastSyncAtMillis = 0L;

    /**
     * VIP时长追加，仅在产生未激活订阅时按需处理入群与历史积压申请。
     */
    @Scheduled(cron = "0 */5 * * * ?", zone = "Asia/Shanghai")
    public void vipLengthAppend() {
        if (!isProd()) {
            return;
        }

        List<VipSubscribeDO> pendingList = syncPayAndExchange(false);
        if (CollectionUtils.isEmpty(pendingList)) {
            return;
        }
        processPendingInactiveSubscribes(pendingList);
    }

    /**
     * 警告和踢出VIP成员，临期成员按所在VIP群分别发送到期提醒。
     */
    @Scheduled(cron = "0 0 8 */1 * ?", zone = "Asia/Shanghai")
    public void warnAndKickVipGroupMember() {
        if (!isProd()) {
            return;
        }

        LocalDate today = currentDate();
        List<VipSubscribeDO> limitList = subscribeDao.lambdaQuery()
                .lt(VipSubscribeDO::getEndDate, today.plusDays(5L))
                .list();
        if (CollectionUtils.isEmpty(limitList)) {
            return;
        }

        List<Long> vipQqIdList = qqUserManager.getGroupQqIdList(projectProperty.getVipGroupId());
        List<Long> vipNoticeQqIdList = qqUserManager.getGroupQqIdList(projectProperty.getVipNoticeGroupId());
        List<Long> warningQqList = new ArrayList<>();
        for (VipSubscribeDO subscribe : limitList) {
            if (subscribe.getEndDate() == null) {
                continue;
            }
            if (subscribe.getEndDate().isBefore(today)) {
                kickVipGroupMember(subscribe, vipQqIdList, vipNoticeQqIdList);
                subscribeDao.removeById(subscribe.getId());
            } else {
                warningQqList.add(subscribe.getQqId());
            }
        }

        sendExpiryWarnings(warningQqList, vipQqIdList, vipNoticeQqIdList);
    }

    /**
     * 同步支付记录并兑换VIP时长，支持事件按需触发时按15秒窗口防抖。
     *
     * @param throttle true表示15秒内跳过重复拉取，供事件按需触发；false表示定时任务强制执行
     * @return 本轮产生或更新的未激活订阅列表
     */
    List<VipSubscribeDO> syncPayAndExchange(boolean throttle) {
        if (throttle && isSyncThrottled()) {
            log.debug("VIP支付同步处于15秒防抖窗口内，跳过本次拉取");
            return List.of();
        }

        syncLock.lock();
        try {
            if (throttle && isSyncThrottled()) {
                log.debug("VIP支付同步处于15秒防抖窗口内，跳过本次拉取");
                return List.of();
            }
            String value = settingDao.querySettingValue(SettingConstants.KEY_ITEM_RECEIVE_LOG_LOAD);
            LocalDateTime from = DateTimeUtils.convertToDateTime(value);
            LocalDateTime to = currentDateTime();
            spiderPayRecord(from, to);
            List<VipSubscribeDO> pendingList = exchangeVipLength();
            settingDao.updateSetting(SettingConstants.KEY_ITEM_RECEIVE_LOG_LOAD, DateTimeUtils.convertToString(to));
            lastSyncAtMillis = currentTimeMillis();
            return pendingList;
        } finally {
            syncLock.unlock();
        }
    }

    /**
     * 处理本轮产生的未激活订阅：已在任一VIP群的直接激活，仍未入群的按需补批一次历史加群申请。
     *
     * @param pendingList 本轮产生或更新的未激活订阅列表
     */
    private void processPendingInactiveSubscribes(List<VipSubscribeDO> pendingList) {
        Set<Long> vipMemberQqSet = loadAllVipGroupMemberQqSet();
        LocalDate today = currentDate();
        List<VipSubscribeDO> notInGroupList = new ArrayList<>();
        for (VipSubscribeDO subscribe : pendingList) {
            if (vipMemberQqSet.contains(subscribe.getQqId())) {
                activateSubscribeIfNeeded(subscribe, today);
            } else {
                notInGroupList.add(subscribe);
            }
        }
        if (!notInGroupList.isEmpty()) {
            applyJoin();
        }
    }

    /**
     * 查询VIP主群和VIP提醒群的群成员QQ号并集。
     *
     * @return 两个VIP群的成员QQ号集合
     */
    private Set<Long> loadAllVipGroupMemberQqSet() {
        Set<Long> qqIdSet = new HashSet<>(qqUserManager.getGroupQqIdList(projectProperty.getVipGroupId()));
        qqIdSet.addAll(qqUserManager.getGroupQqIdList(projectProperty.getVipNoticeGroupId()));
        return qqIdSet;
    }

    /**
     * 判断支付同步是否处于15秒防抖窗口内。
     *
     * @return true表示处于防抖窗口内应跳过同步
     */
    private boolean isSyncThrottled() {
        if (lastSyncAtMillis <= 0L) {
            return false;
        }
        long elapsed = currentTimeMillis() - lastSyncAtMillis;
        return elapsed >= 0L && elapsed < SYNC_THROTTLE_MILLIS;
    }

    /**
     * 实时处理群加群请求事件，有效VIP用户立即批准入群并幂等激活订阅。
     *
     * @param event 群加群请求事件
     */
    public void handleGroupJoinRequest(QqGroupRequestEvent event) {
        if (!isProd() || event == null || !"add".equals(event.getSubType()) || !isVipGroup(event.getGroupId())
                || event.getUserId() <= 0 || !StringUtils.hasText(event.getFlag())) {
            return;
        }

        LocalDate today = currentDate();
        VipSubscribeDO subscribe = findSubscribeByQqId(event.getUserId());
        if (!isValidSubscribe(subscribe, today)) {
            syncPayAndExchange(true);
            subscribe = findSubscribeByQqId(event.getUserId());
        }
        if (!isValidSubscribe(subscribe, today)) {
            log.info("QQ {} 无有效VIP订阅，忽略入群申请, groupId={}", event.getUserId(), event.getGroupId());
            return;
        }

        bot.sendRequest(new AuditJoinGroupReqParam(event.getFlag(), event.getSubType()), String.class);
        activateSubscribeIfNeeded(subscribe, today);
        log.info("已自动批准VIP群入群申请, qqId={}, groupId={}", event.getUserId(), event.getGroupId());
    }

    /**
     * 处理群成员增减通知事件。
     *
     * @param event 群成员增减通知事件
     */
    public void handleGroupMemberNotice(QqGroupMemberNoticeEvent event) {
        if (!isProd() || event == null || !isVipGroup(event.getGroupId()) || event.getUserId() <= 0) {
            return;
        }

        if ("group_increase".equals(event.getNoticeType())) {
            handleGroupIncrease(event);
        } else if ("group_decrease".equals(event.getNoticeType())) {
            handleGroupDecrease(event);
        }
    }

    /**
     * 处理成员进群：幂等激活该QQ对应的未激活订阅。
     *
     * @param event 群成员增加通知事件
     */
    private void handleGroupIncrease(QqGroupMemberNoticeEvent event) {
        VipSubscribeDO subscribe = findSubscribeByQqId(event.getUserId());
        if (subscribe == null) {
            syncPayAndExchange(true);
            subscribe = findSubscribeByQqId(event.getUserId());
        }
        activateSubscribeIfNeeded(subscribe, currentDate());
    }

    /**
     * 处理成员退群：仅在主动退群且两个VIP群都不再包含该成员时冻结剩余订阅时长。
     *
     * @param event 群成员减少通知事件
     */
    private void handleGroupDecrease(QqGroupMemberNoticeEvent event) {
        if (!"leave".equals(event.getSubType())) {
            return;
        }

        long otherGroupId = resolveOtherVipGroupId(event.getGroupId());
        List<Long> otherGroupMemberList = qqUserManager.getGroupQqIdList(otherGroupId);
        if (CollectionUtils.isEmpty(otherGroupMemberList)) {
            log.warn("QQ {} 退出VIP群 {} 时无法确认另一VIP群 {} 成员列表，跳过冻结以避免误冻结",
                    event.getUserId(), event.getGroupId(), otherGroupId);
            return;
        }
        if (otherGroupMemberList.contains(event.getUserId())) {
            log.info("QQ {} 仍在VIP群 {} 中，不冻结订阅", event.getUserId(), otherGroupId);
            return;
        }

        VipSubscribeDO subscribe = findSubscribeByQqId(event.getUserId());
        if (subscribe == null || subscribe.getStartDate() == null || subscribe.getEndDate() == null) {
            return;
        }
        LocalDate today = currentDate();
        long remainDays = ChronoUnit.DAYS.between(today, subscribe.getEndDate());
        if (remainDays <= 0) {
            log.info("QQ {} 剩余天数 {} 不大于0，不冻结订阅", event.getUserId(), remainDays);
            return;
        }
        freezeSubscribe(subscribe, remainDays);
    }

    /**
     * 解析退出群对应的另一个VIP群ID。
     *
     * @param groupId 本次退出的VIP群ID
     * @return 另一个VIP群ID
     */
    private long resolveOtherVipGroupId(long groupId) {
        if (groupId == projectProperty.getVipGroupId()) {
            return projectProperty.getVipNoticeGroupId();
        }
        return projectProperty.getVipGroupId();
    }

    /**
     * 使用lambdaUpdate显式置空起止日期并回写剩余天数，完成订阅冻结。
     *
     * @param subscribe  需要冻结的订阅
     * @param remainDays 剩余天数
     */
    private void freezeSubscribe(VipSubscribeDO subscribe, long remainDays) {
        subscribeDao.lambdaUpdate()
                .set(VipSubscribeDO::getSubscribeLength, (int) remainDays)
                .set(VipSubscribeDO::getStartDate, null)
                .set(VipSubscribeDO::getEndDate, null)
                .eq(VipSubscribeDO::getId, subscribe.getId())
                .update();
        log.info("QQ {} 已退出全部VIP群，冻结订阅 {} 天", subscribe.getQqId(), remainDays);
    }

    /**
     * 判断订阅当前是否有效。
     *
     * @param subscribe 订阅记录
     * @param today     当前业务日期
     * @return true表示订阅有效
     */
    private boolean isValidSubscribe(VipSubscribeDO subscribe, LocalDate today) {
        if (subscribe == null) {
            return false;
        }
        if (subscribe.getEndDate() == null) {
            return subscribe.getSubscribeLength() != null && subscribe.getSubscribeLength() > 0;
        }
        return !subscribe.getEndDate().isBefore(today);
    }

    /**
     * 按QQ号查询VIP订阅记录。
     *
     * @param qqId QQ号
     * @return 订阅记录，不存在时返回null
     */
    private VipSubscribeDO findSubscribeByQqId(long qqId) {
        List<VipSubscribeDO> subscribeList = subscribeDao.lambdaQuery()
                .eq(VipSubscribeDO::getQqId, qqId)
                .list();
        if (CollectionUtils.isEmpty(subscribeList)) {
            return null;
        }
        return subscribeList.getFirst();
    }

    /**
     * 幂等激活未开始的订阅，设置起始日期和结束日期。
     *
     * @param subscribe 订阅记录
     * @param today     当前业务日期
     */
    private void activateSubscribeIfNeeded(VipSubscribeDO subscribe, LocalDate today) {
        if (subscribe == null || subscribe.getStartDate() != null
                || subscribe.getSubscribeLength() == null || subscribe.getSubscribeLength() <= 0) {
            return;
        }
        subscribe.setStartDate(today);
        subscribe.setEndDate(today.plusDays(subscribe.getSubscribeLength()));
        subscribeDao.updateById(subscribe);
        log.info("VIP订阅已激活, subscribeId={}, qqId={}, startDate={}, endDate={}",
                subscribe.getId(), subscribe.getQqId(), subscribe.getStartDate(), subscribe.getEndDate());
    }

    /**
     * 判断是否为生产环境。
     *
     * @return true表示生产环境
     */
    private boolean isProd() {
        return BotConstants.ENV_PROD.equals(projectProperty.getEnv());
    }

    /**
     * 判断群是否为VIP主群或VIP提醒群。
     *
     * @param groupId 群号
     * @return true表示属于VIP群
     */
    private boolean isVipGroup(long groupId) {
        return groupId == projectProperty.getVipGroupId() || groupId == projectProperty.getVipNoticeGroupId();
    }

    /**
     * 将到期成员从所在VIP群踢出。
     *
     * @param subscribe         已到期订阅
     * @param vipQqIdList       VIP主群成员QQ列表
     * @param vipNoticeQqIdList VIP提醒群成员QQ列表
     */
    private void kickVipGroupMember(VipSubscribeDO subscribe, List<Long> vipQqIdList, List<Long> vipNoticeQqIdList) {
        if (vipQqIdList.contains(subscribe.getQqId())) {
            bot.sendRequest(new KickGroupMemberReqParam(
                    projectProperty.getVipGroupId(), subscribe.getQqId()), String.class);
        }
        if (vipNoticeQqIdList.contains(subscribe.getQqId())) {
            bot.sendRequest(new KickGroupMemberReqParam(
                    projectProperty.getVipNoticeGroupId(), subscribe.getQqId()), String.class);
        }
    }

    /**
     * 向临期成员所在VIP群分别发送到期提醒，主群成员不再在提醒群重复@。
     *
     * @param warningQqList     临期成员QQ列表
     * @param vipQqIdList       VIP主群成员QQ列表
     * @param vipNoticeQqIdList VIP提醒群成员QQ列表
     */
    private void sendExpiryWarnings(List<Long> warningQqList, List<Long> vipQqIdList, List<Long> vipNoticeQqIdList) {
        if (warningQqList.isEmpty()) {
            return;
        }
        List<Long> mainGroupWarningQqList = warningQqList.stream()
                .filter(vipQqIdList::contains)
                .distinct()
                .toList();
        List<Long> noticeOnlyWarningQqList = warningQqList.stream()
                .filter(qqId -> !vipQqIdList.contains(qqId) && vipNoticeQqIdList.contains(qqId))
                .distinct()
                .toList();
        sendExpiryWarningMsg(projectProperty.getVipGroupId(), mainGroupWarningQqList);
        sendExpiryWarningMsg(projectProperty.getVipNoticeGroupId(), noticeOnlyWarningQqList);
    }

    /**
     * 向指定VIP群发送到期提醒消息。
     *
     * @param groupId 目标群号
     * @param qqList  需要提醒的QQ列表
     */
    private void sendExpiryWarningMsg(long groupId, List<Long> qqList) {
        if (CollectionUtils.isEmpty(qqList)) {
            return;
        }
        List<AtQqMsg> atList = qqList.stream().map(AtQqMsg::new).toList();
        TextQqMsg warningMsg = new TextQqMsg("""

                以下成员的订阅将在5天内到期，续订方式见金眼交流群公告。
                到期后会自动退出群聊，如需继续使用请提前办理。""");
        BotHttpReqParam param = new GroupMsgHttpBuilder()
                .setGroupId(groupId)
                .addMsg(atList).addMsg(warningMsg).build();
        bot.sendRequest(param, String.class);
    }

    /**
     * 爬取支付记录
     *
     * @param from 查询开始时间
     * @param to   查询结束时间
     */
    private void spiderPayRecord(LocalDateTime from, LocalDateTime to) {
        int limit = 100;
        TornUserLogDTO param;
        TornUserLogVO resp;
        LocalDateTime queryTo = to;
        List<VipPayRecordDO> payList = new ArrayList<>();
        TornApiKeyDO key = new TornApiKeyDO(0L, projectProperty.getScanVipToken());

        do {
            param = new TornUserLogDTO(TornUserLogTypeEnum.ITEM_RECEIVE, from, queryTo, limit);
            resp = tornApi.sendRequest(param, key, TornUserLogVO.class);
            if (resp == null || CollectionUtils.isEmpty(resp.getLog())) {
                break;
            }

            resp.getLog().stream()
                    .filter(l -> StringUtils.hasText(l.getData().getMessage()))
                    .filter(l -> TornConstants.VALID_SUBSCRIBE.equalsIgnoreCase(
                            l.getData().getMessage().replace("-", "").replace(" ", "")))
                    .forEach(l -> payList.addAll(l.convert2DO(userManager)));
            List<VipPayRecordDO> dataLit = buildDataList(payList);
            if (!CollectionUtils.isEmpty(dataLit)) {
                payRecordDao.saveBatch(dataLit);
            }

            queryTo = DateTimeUtils.convertToDateTime(resp.getLog().getLast().getTimestamp());
            try {
                Thread.sleep(1000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        } while (resp.getLog().size() >= limit);
    }

    /**
     * 兑换VIP时长。
     *
     * @return 本轮产生或更新的未激活订阅列表
     */
    private List<VipSubscribeDO> exchangeVipLength() {
        List<VipPayRecordDO> balanceList = payRecordDao.lambdaQuery()
                .eq(VipPayRecordDO::getItemId, 206)
                .gt(VipPayRecordDO::getRemainQty, 0)
                .isNotNull(VipPayRecordDO::getQqId)
                .orderByAsc(VipPayRecordDO::getLogTime)
                .list();
        if (CollectionUtils.isEmpty(balanceList)) {
            return List.of();
        }

        log.info("开始处理VIP时长兑换，待处理记录数: {}", balanceList.size());
        Map<Long, List<VipPayRecordDO>> userRecordsMap = balanceList.stream()
                .collect(Collectors.groupingBy(VipPayRecordDO::getUserId, LinkedHashMap::new, Collectors.toList()));

        Map<Long, Integer> userVipDaysMap = new HashMap<>();
        List<VipPayRecordDO> recordsToUpdate = new ArrayList<>();
        for (Map.Entry<Long, List<VipPayRecordDO>> entry : userRecordsMap.entrySet()) {
            long userId = entry.getKey();
            List<VipPayRecordDO> userRecords = entry.getValue();

            int vipDays = calcVipDays(userId, userRecords, recordsToUpdate);
            if (vipDays > 0) {
                userVipDaysMap.put(userId, vipDays);
            }
        }

        if (!recordsToUpdate.isEmpty()) {
            boolean updateSuccess = payRecordDao.updateBatchById(recordsToUpdate);
            if (!updateSuccess) {
                log.error("批量更新VIP支付记录失败");
                throw new BizException("批量更新VIP支付记录失败");
            }
            log.info("成功更新 {} 条VIP支付记录", recordsToUpdate.size());
        }

        List<VipSubscribeDO> pendingList = saveVipLength(userVipDaysMap);
        log.info("VIP时长兑换完成，共 {} 个用户获得时长", userVipDaysMap.size());
        return pendingList;
    }

    /**
     * 批准加群申请。
     */
    private void applyJoin() {
        ResponseEntity<GroupSysMsgRec> resp = bot.sendRequest(new GroupSysMsgReqParam(), GroupSysMsgRec.class);
        List<GroupSysMsgJoinRec> joinRequests = extractJoinRequests(resp);
        if (CollectionUtils.isEmpty(joinRequests)) {
            return;
        }

        List<GroupSysMsgJoinRec> applyList = joinRequests.stream()
                .filter(m -> isVipGroup(m.getGroupId()))
                .filter(m -> !m.isChecked())
                .toList();
        if (CollectionUtils.isEmpty(applyList)) {
            return;
        }

        List<Long> qqIdList = applyList.stream().map(GroupSysMsgJoinRec::getInvitorUin).toList();
        List<VipSubscribeDO> subscribeList = subscribeDao.lambdaQuery().in(VipSubscribeDO::getQqId, qqIdList).list();
        if (CollectionUtils.isEmpty(subscribeList)) {
            return;
        }
        for (GroupSysMsgJoinRec apply : applyList) {
            handleJoinApply(apply, subscribeList);
        }
    }

    /**
     * 从群系统消息响应中安全提取未处理的加群请求列表。
     *
     * @param resp 群系统消息响应
     * @return 加群请求列表，响应为空时返回空列表
     */
    private List<GroupSysMsgJoinRec> extractJoinRequests(ResponseEntity<GroupSysMsgRec> resp) {
        if (resp == null || resp.getBody() == null || resp.getBody().getData() == null
                || CollectionUtils.isEmpty(resp.getBody().getData().getJoinRequests())) {
            return List.of();
        }
        return resp.getBody().getData().getJoinRequests();
    }

    /**
     * 处理单条历史加群申请：命中订阅则批准入群并幂等激活。
     *
     * @param apply         加群申请
     * @param subscribeList 已查询到的订阅列表
     */
    private void handleJoinApply(GroupSysMsgJoinRec apply, List<VipSubscribeDO> subscribeList) {
        VipSubscribeDO subscribe = subscribeList.stream()
                .filter(s -> Objects.equals(s.getQqId(), apply.getInvitorUin()))
                .findAny()
                .orElse(null);
        if (subscribe == null) {
            return;
        }
        bot.sendRequest(new AuditJoinGroupReqParam(apply.getRequestId()), String.class);
        activateSubscribeIfNeeded(subscribe, currentDate());
    }

    /**
     * 构建可以插入的数据列表
     *
     * @param recordList 待保存的支付记录
     * @return 过滤掉已存在日志ID后的支付记录列表
     */
    private List<VipPayRecordDO> buildDataList(List<VipPayRecordDO> recordList) {
        if (CollectionUtils.isEmpty(recordList)) {
            return List.of();
        }

        List<String> logIdList = recordList.stream().map(VipPayRecordDO::getLogId).toList();
        List<VipPayRecordDO> oldDataList = payRecordDao.lambdaQuery().in(VipPayRecordDO::getLogId, logIdList).list();
        List<String> oldLogIdList = oldDataList.stream().map(VipPayRecordDO::getLogId).toList();

        return recordList.stream()
                .filter(r -> !oldLogIdList.contains(r.getLogId()))
                .toList();
    }

    /**
     * 计算VIP时长
     *
     * @param userId          用户ID
     * @param userRecords     用户的支付记录
     * @param recordsToUpdate 需要更新剩余数量的支付记录
     * @return 本次兑换增加的VIP天数
     */
    private int calcVipDays(long userId, List<VipPayRecordDO> userRecords, List<VipPayRecordDO> recordsToUpdate) {
        int totalRemainQty = userRecords.stream()
                .mapToInt(VipPayRecordDO::getRemainQty)
                .sum();
        int exchangeCount = totalRemainQty / 2;
        int vipDays = exchangeCount * 31;
        int needDeductQty = exchangeCount * 2;

        if (exchangeCount == 0) {
            log.debug("用户 {} 道具数量不足2个，暂不兑换，剩余数量: {}", userId, totalRemainQty);
            return 0;
        }

        log.info("用户 {} 可兑换 {} 次，增加 {} 天VIP，消耗道具 {} 个，剩余 {} 个",
                userId, exchangeCount, vipDays, needDeductQty, totalRemainQty - needDeductQty);
        int remainingToDeduct = needDeductQty;
        for (VipPayRecordDO payRecord : userRecords) {
            if (remainingToDeduct <= 0) {
                break;
            }

            int currentRemain = payRecord.getRemainQty();
            if (currentRemain <= remainingToDeduct) {
                // 当前记录的道具全部消耗
                payRecord.setRemainQty(0);
                remainingToDeduct -= currentRemain;
                log.debug("记录 {} 全部消耗，原剩余: {}", payRecord.getId(), currentRemain);
            } else {
                // 当前记录的道具部分消耗
                payRecord.setRemainQty(currentRemain - remainingToDeduct);
                log.debug("记录 {} 部分消耗，原剩余: {}，扣除: {}，新剩余: {}",
                        payRecord.getId(), currentRemain, remainingToDeduct, payRecord.getRemainQty());
                remainingToDeduct = 0;
            }

            recordsToUpdate.add(payRecord);
        }
        return vipDays;
    }

    /**
     * 保存VIP时长。
     *
     * @param userVipDaysMap 用户ID到本次增加天数的映射
     * @return 本轮产生或更新的未激活订阅列表
     */
    private List<VipSubscribeDO> saveVipLength(Map<Long, Integer> userVipDaysMap) {
        if (CollectionUtils.isEmpty(userVipDaysMap)) {
            return List.of();
        }

        List<VipSubscribeDO> subscribeList = subscribeDao.lambdaQuery()
                .in(VipSubscribeDO::getUserId, userVipDaysMap.keySet())
                .list();
        List<VipSubscribeDO> newDataList = new ArrayList<>();
        List<VipSubscribeDO> pendingList = new ArrayList<>();
        for (Map.Entry<Long, Integer> entry : userVipDaysMap.entrySet()) {
            VipSubscribeDO subscribe = subscribeList.stream()
                    .filter(s -> s.getUserId().equals(entry.getKey())).findAny().orElse(null);
            if (subscribe != null) {
                subscribe.setSubscribeLength(subscribe.getSubscribeLength() + entry.getValue());
                if (subscribe.getEndDate() != null) {
                    subscribe.setEndDate(subscribe.getEndDate().plusDays(entry.getValue()));
                }
                subscribeDao.updateById(subscribe);
                collectInactiveSubscribe(pendingList, subscribe);
            } else {
                TornUserDO user = userManager.getUserById(entry.getKey());
                VipSubscribeDO newSubscribe = new VipSubscribeDO(user, entry.getValue());
                newDataList.add(newSubscribe);
                collectInactiveSubscribe(pendingList, newSubscribe);
            }
        }

        if (!CollectionUtils.isEmpty(newDataList)) {
            subscribeDao.saveBatch(newDataList);
        }
        return pendingList;
    }

    /**
     * 若订阅尚未激活且时长大于0，则加入本轮待处理列表。
     *
     * @param pendingList 本轮待处理未激活订阅列表
     * @param subscribe   订阅记录
     */
    private void collectInactiveSubscribe(List<VipSubscribeDO> pendingList, VipSubscribeDO subscribe) {
        if (subscribe.getStartDate() == null && subscribe.getSubscribeLength() != null
                && subscribe.getSubscribeLength() > 0) {
            pendingList.add(subscribe);
        }
    }

    /**
     * 获取当前东八区日期时间，供测试覆写时间源。
     *
     * @return 当前东八区日期时间
     */
    protected LocalDateTime currentDateTime() {
        return LocalDateTime.now(DateTimeUtils.DEFAULT_ZONE);
    }

    /**
     * 获取当前东八区日期，供测试覆写时间源。
     *
     * @return 当前东八区日期
     */
    protected LocalDate currentDate() {
        return currentDateTime().toLocalDate();
    }

    /**
     * 获取当前毫秒时间戳，供防抖窗口判断及测试覆写时间源。
     *
     * @return 当前毫秒时间戳
     */
    protected long currentTimeMillis() {
        return System.currentTimeMillis();
    }
}
