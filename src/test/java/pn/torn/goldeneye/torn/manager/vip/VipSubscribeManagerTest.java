package pn.torn.goldeneye.torn.manager.vip;

import com.baomidou.mybatisplus.core.toolkit.support.SFunction;
import com.baomidou.mybatisplus.extension.conditions.query.LambdaQueryChainWrapper;
import com.baomidou.mybatisplus.extension.conditions.update.LambdaUpdateChainWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;
import pn.torn.goldeneye.base.bot.Bot;
import pn.torn.goldeneye.base.bot.BotHttpReqParam;
import pn.torn.goldeneye.base.torn.TornApi;
import pn.torn.goldeneye.configuration.property.ProjectProperty;
import pn.torn.goldeneye.constants.bot.BotConstants;
import pn.torn.goldeneye.constants.torn.SettingConstants;
import pn.torn.goldeneye.napcat.receive.apply.GroupSysMsgRec;
import pn.torn.goldeneye.napcat.receive.event.QqGroupMemberNoticeEvent;
import pn.torn.goldeneye.napcat.receive.event.QqGroupRequestEvent;
import pn.torn.goldeneye.napcat.receive.member.GroupMemberDataRec;
import pn.torn.goldeneye.napcat.receive.member.GroupMemberRec;
import pn.torn.goldeneye.napcat.send.AuditJoinGroupReqParam;
import pn.torn.goldeneye.napcat.send.GroupMemberReqParam;
import pn.torn.goldeneye.napcat.send.GroupSysMsgReqParam;
import pn.torn.goldeneye.napcat.send.KickGroupMemberReqParam;
import pn.torn.goldeneye.napcat.send.msg.GroupMsgReqParam;
import pn.torn.goldeneye.napcat.send.msg.data.AtMsgData;
import pn.torn.goldeneye.napcat.send.msg.param.QqMsgParam;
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
import pn.torn.goldeneye.utils.JsonUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * VIP订阅管理事件驱动与冻结升级测试。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.29
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("VipSubscribeManager VIP入群与冻结测试")
class VipSubscribeManagerTest {
    private static final long VIP_GROUP_ID = 1001L;
    private static final long NOTICE_GROUP_ID = 1002L;
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 29);
    private static final LocalDateTime NOW = TODAY.atTime(12, 0);

    @Mock
    private Bot bot;
    @Mock
    private TornApi tornApi;
    @Mock
    private TornUserManager userManager;
    @Mock
    private TornQqUserManager qqUserManager;
    @Mock
    private VipSubscribeDAO subscribeDao;
    @Mock
    private VipPayRecordDAO payRecordDao;
    @Mock
    private SysSettingDAO settingDao;
    @Mock
    private ProjectProperty projectProperty;

    private TestableVipSubscribeManager manager;

    @BeforeEach
    void setUp() {
        manager = new TestableVipSubscribeManager(bot, tornApi, userManager, qqUserManager,
                subscribeDao, payRecordDao, settingDao, projectProperty, NOW);
        lenient().when(projectProperty.getEnv()).thenReturn(BotConstants.ENV_PROD);
        lenient().when(projectProperty.getVipGroupId()).thenReturn(VIP_GROUP_ID);
        lenient().when(projectProperty.getVipNoticeGroupId()).thenReturn(NOTICE_GROUP_ID);
        lenient().when(projectProperty.getScanVipToken()).thenReturn("token");
    }

    @Test
    @DisplayName("已有有效订阅的加群申请立即批注入群且不触发支付同步")
    void handleGroupJoinRequest_validSubscribe_shouldApproveImmediately() {
        VipSubscribeDO subscribe = subscribe(1L, 5001L, TODAY.minusDays(5), TODAY.plusDays(10), 30);
        stubSubscribeQuery(List.of(subscribe));
        when(bot.sendRequest(any(), eq(String.class))).thenReturn(ResponseEntity.ok("ok"));

        manager.handleGroupJoinRequest(requestEvent(VIP_GROUP_ID, 5001L, "add", "flag-1"));

        ArgumentCaptor<BotHttpReqParam> captor = ArgumentCaptor.forClass(BotHttpReqParam.class);
        verify(bot).sendRequest(captor.capture(), eq(String.class));
        AuditJoinGroupReqParam param = (AuditJoinGroupReqParam) captor.getValue();
        assertEquals("/set_group_add_request", param.uri());
        String body = JsonUtils.objToJson(param.body());
        assertTrue(body.contains("\"flag\":\"flag-1\""));
        assertTrue(body.contains("\"sub_type\":\"add\""));
        assertTrue(body.contains("\"approve\":true"));
        verify(subscribeDao, never()).updateById(any());
        verifyNoInteractions(tornApi);
    }

    @Test
    @DisplayName("无订阅时按需同步支付并兑换后立即批准入群且激活订阅")
    void handleGroupJoinRequest_withoutSubscribe_shouldSyncPayAndApprove() {
        VipSubscribeDO pending = subscribe(2L, 5001L, null, null, 31);
        stubSubscribeQuery(List.of(), List.of(pending));
        stubPaySyncEmptyResult();
        when(bot.sendRequest(any(), eq(String.class))).thenReturn(ResponseEntity.ok("ok"));

        manager.handleGroupJoinRequest(requestEvent(VIP_GROUP_ID, 5001L, "add", "flag-2"));

        verify(tornApi, times(1)).sendRequest(any(TornUserLogDTO.class), any(TornApiKeyDO.class),
                eq(TornUserLogVO.class));
        verify(settingDao).updateSetting(eq(SettingConstants.KEY_ITEM_RECEIVE_LOG_LOAD), any());
        verify(bot).sendRequest(any(AuditJoinGroupReqParam.class), eq(String.class));
        verify(subscribeDao).updateById(pending);
        assertEquals(TODAY, pending.getStartDate());
        assertEquals(TODAY.plusDays(31), pending.getEndDate());
    }

    @Test
    @DisplayName("事件按需同步支付在15秒内防抖，过期后允许再次同步")
    void handleGroupJoinRequest_withoutSubscribe_shouldThrottleSyncWithinFifteenSeconds() {
        stubSubscribeQuery(List.of());
        stubPaySyncEmptyResult();

        manager.handleGroupJoinRequest(requestEvent(VIP_GROUP_ID, 5001L, "add", "flag-1"));
        manager.handleGroupJoinRequest(requestEvent(VIP_GROUP_ID, 5001L, "add", "flag-2"));

        verify(tornApi, times(1)).sendRequest(any(TornUserLogDTO.class), any(TornApiKeyDO.class),
                eq(TornUserLogVO.class));
        verify(settingDao, times(1)).updateSetting(eq(SettingConstants.KEY_ITEM_RECEIVE_LOG_LOAD), any());
        verifyNoInteractions(bot);

        manager.setNow(NOW.plusSeconds(16));
        manager.handleGroupJoinRequest(requestEvent(VIP_GROUP_ID, 5001L, "add", "flag-3"));

        verify(tornApi, times(2)).sendRequest(any(TornUserLogDTO.class), any(TornApiKeyDO.class),
                eq(TornUserLogVO.class));
        verify(settingDao, times(2)).updateSetting(eq(SettingConstants.KEY_ITEM_RECEIVE_LOG_LOAD), any());
    }

    @Test
    @DisplayName("非生产环境忽略群加群请求事件")
    void handleGroupJoinRequest_nonProd_shouldIgnore() {
        when(projectProperty.getEnv()).thenReturn("dev");

        manager.handleGroupJoinRequest(requestEvent(VIP_GROUP_ID, 5001L, "add", "flag-1"));

        verifyNoInteractions(subscribeDao, qqUserManager, bot, tornApi);
    }

    @Test
    @DisplayName("非add子类型、非VIP群、无Flag的加群请求均忽略")
    void handleGroupJoinRequest_invalidGuards_shouldIgnore() {
        manager.handleGroupJoinRequest(requestEvent(VIP_GROUP_ID, 5001L, "invite", "flag-1"));
        manager.handleGroupJoinRequest(requestEvent(9999L, 5001L, "add", "flag-1"));
        manager.handleGroupJoinRequest(requestEvent(VIP_GROUP_ID, 0L, "add", "flag-1"));
        manager.handleGroupJoinRequest(requestEvent(VIP_GROUP_ID, 5001L, "add", " "));

        verifyNoInteractions(subscribeDao, qqUserManager, bot, tornApi);
    }

    @Test
    @DisplayName("手动审批后的进群事件自动激活订阅且重复事件幂等")
    void handleGroupMemberNotice_groupIncrease_shouldActivateIdempotently() {
        VipSubscribeDO subscribe = subscribe(1L, 5001L, null, null, 30);
        stubSubscribeQuery(List.of(subscribe));

        manager.handleGroupMemberNotice(noticeEvent("group_increase", "approve", VIP_GROUP_ID, 5001L));
        manager.handleGroupMemberNotice(noticeEvent("group_increase", "approve", VIP_GROUP_ID, 5001L));

        assertEquals(TODAY, subscribe.getStartDate());
        assertEquals(TODAY.plusDays(30), subscribe.getEndDate());
        verify(subscribeDao, times(1)).updateById(subscribe);
        verifyNoInteractions(bot, tornApi);
    }

    @Test
    @DisplayName("进群事件无订阅记录时按需同步支付后重查并激活")
    void handleGroupMemberNotice_groupIncreaseWithoutSubscribe_shouldSyncThenActivate() {
        VipSubscribeDO subscribe = subscribe(3L, 5001L, null, null, 15);
        stubSubscribeQuery(List.of(), List.of(subscribe));
        stubPaySyncEmptyResult();

        manager.handleGroupMemberNotice(noticeEvent("group_increase", "approve", VIP_GROUP_ID, 5001L));

        verify(tornApi, times(1)).sendRequest(any(TornUserLogDTO.class), any(TornApiKeyDO.class),
                eq(TornUserLogVO.class));
        assertEquals(TODAY, subscribe.getStartDate());
        assertEquals(TODAY.plusDays(15), subscribe.getEndDate());
        verify(subscribeDao).updateById(subscribe);
    }

    @ParameterizedTest
    @CsvSource({"1001, 1002", "1002, 1001"})
    @DisplayName("主动退群但仍在另一个VIP群时不冻结")
    void handleGroupMemberNotice_leaveButStillInOtherVipGroup_shouldNotFreeze(long leaveGroupId, long otherGroupId) {
        when(qqUserManager.getGroupQqIdList(otherGroupId)).thenReturn(List.of(5001L, 8888L));

        manager.handleGroupMemberNotice(noticeEvent("group_decrease", "leave", leaveGroupId, 5001L));

        verify(qqUserManager).getGroupQqIdList(otherGroupId);
        verifyNoInteractions(subscribeDao, bot);
    }

    @Test
    @DisplayName("主动退群且两个VIP群都不在时冻结剩余天数并以lambdaUpdate置空日期")
    void handleGroupMemberNotice_leaveAllVipGroups_shouldFreezeRemainingDays() {
        when(qqUserManager.getGroupQqIdList(NOTICE_GROUP_ID)).thenReturn(List.of(8888L));
        VipSubscribeDO subscribe = subscribe(9L, 5001L, TODAY.minusDays(10), TODAY.plusDays(20), 30);
        stubSubscribeQuery(List.of(subscribe));
        LambdaUpdateChainWrapper<VipSubscribeDO> updateWrapper = stubUpdateWrapper();

        manager.handleGroupMemberNotice(noticeEvent("group_decrease", "leave", VIP_GROUP_ID, 5001L));

        verify(updateWrapper).set(any(), eq(20));
        verify(updateWrapper, times(2)).set(any(), isNull());
        verify(updateWrapper).eq(any(), eq(9L));
        verify(updateWrapper).update();
        verify(subscribeDao, never()).updateById(any());
    }

    @Test
    @DisplayName("连续退出两个VIP群时依靠事件缓存同步正确冻结")
    void handleGroupMemberNotice_leaveBothGroupsConsecutively_shouldFreezeOnSecondLeave() {
        TornQqUserManager realQqUserManager = new TornQqUserManager(bot);
        when(bot.sendRequest(any(GroupMemberReqParam.class), eq(GroupMemberRec.class))).thenAnswer(invocation -> {
            GroupMemberReqParam param = invocation.getArgument(0);
            long groupId = JsonUtils.getNode(JsonUtils.objToJson(param.body()), "group_id").asLong();
            if (groupId == VIP_GROUP_ID) {
                return ResponseEntity.ok(memberRec(5001L, 7001L));
            }
            return ResponseEntity.ok(memberRec(5001L, 7002L));
        });
        TestableVipSubscribeManager realCacheManager = new TestableVipSubscribeManager(bot, tornApi, userManager,
                realQqUserManager, subscribeDao, payRecordDao, settingDao, projectProperty, NOW);
        assertEquals(List.of(5001L, 7001L), realQqUserManager.getGroupQqIdList(VIP_GROUP_ID));
        assertEquals(List.of(5001L, 7002L), realQqUserManager.getGroupQqIdList(NOTICE_GROUP_ID));

        VipSubscribeDO subscribe = subscribe(9L, 5001L, TODAY.minusDays(5), TODAY.plusDays(20), 25);
        stubSubscribeQuery(List.of(subscribe));
        LambdaUpdateChainWrapper<VipSubscribeDO> updateWrapper = stubUpdateWrapper();

        realQqUserManager.removeCachedMember(VIP_GROUP_ID, 5001L);
        realCacheManager.handleGroupMemberNotice(noticeEvent("group_decrease", "leave", VIP_GROUP_ID, 5001L));
        verify(subscribeDao, never()).lambdaUpdate();

        realQqUserManager.removeCachedMember(NOTICE_GROUP_ID, 5001L);
        realCacheManager.handleGroupMemberNotice(noticeEvent("group_decrease", "leave", NOTICE_GROUP_ID, 5001L));

        verify(updateWrapper).set(any(), eq(20));
        verify(updateWrapper, times(2)).set(any(), isNull());
        verify(updateWrapper).update();
        verify(bot, times(2)).sendRequest(any(GroupMemberReqParam.class), eq(GroupMemberRec.class));
    }

    @ParameterizedTest
    @CsvSource({"kick", "kick_me"})
    @DisplayName("被踢出群不触发退群冻结")
    void handleGroupMemberNotice_kicked_shouldNotFreeze(String subType) {
        manager.handleGroupMemberNotice(noticeEvent("group_decrease", subType, VIP_GROUP_ID, 5001L));

        verifyNoInteractions(qqUserManager, subscribeDao, bot);
    }

    @Test
    @DisplayName("当天到期剩余天数为0不冻结")
    void handleGroupMemberNotice_leaveWhenRemainDaysZero_shouldNotFreeze() {
        when(qqUserManager.getGroupQqIdList(NOTICE_GROUP_ID)).thenReturn(List.of(8888L));
        VipSubscribeDO subscribe = subscribe(9L, 5001L, TODAY.minusDays(30), TODAY, 30);
        stubSubscribeQuery(List.of(subscribe));

        manager.handleGroupMemberNotice(noticeEvent("group_decrease", "leave", VIP_GROUP_ID, 5001L));

        verify(subscribeDao, never()).lambdaUpdate();
        verify(subscribeDao, never()).updateById(any());
    }

    @Test
    @DisplayName("退群时另一个VIP群成员列表为空无法确认时不冻结，避免误冻结在群付费用户")
    void handleGroupMemberNotice_leaveOtherGroupMembersEmpty_shouldNotFreeze() {
        when(qqUserManager.getGroupQqIdList(NOTICE_GROUP_ID)).thenReturn(List.of());

        manager.handleGroupMemberNotice(noticeEvent("group_decrease", "leave", VIP_GROUP_ID, 5001L));

        verify(qqUserManager).getGroupQqIdList(NOTICE_GROUP_ID);
        verifyNoInteractions(subscribeDao, bot);
    }

    @Test
    @DisplayName("冻结后再次进群自动恢复计费")
    void handleGroupMemberNotice_rejoinAfterFreeze_shouldResumeBilling() {
        VipSubscribeDO frozen = subscribe(9L, 5001L, null, null, 20);
        stubSubscribeQuery(List.of(frozen));

        manager.handleGroupMemberNotice(noticeEvent("group_increase", "approve", VIP_GROUP_ID, 5001L));

        assertEquals(TODAY, frozen.getStartDate());
        assertEquals(TODAY.plusDays(20), frozen.getEndDate());
        verify(subscribeDao).updateById(frozen);
        verifyNoInteractions(bot);
    }

    @Test
    @DisplayName("定时追加无未激活新订阅时不查询群系统消息也不碰NapCat")
    void vipLengthAppend_noInactiveNewSubscribe_shouldNotTouchNapCat() {
        when(settingDao.querySettingValue(SettingConstants.KEY_ITEM_RECEIVE_LOG_LOAD))
                .thenReturn("2026-12-29 00:00:00");
        when(tornApi.sendRequest(any(TornUserLogDTO.class), any(TornApiKeyDO.class), eq(TornUserLogVO.class)))
                .thenReturn(null);
        stubEmptyPayRecordQuery();

        manager.vipLengthAppend();

        verify(tornApi).sendRequest(any(TornUserLogDTO.class), any(TornApiKeyDO.class), eq(TornUserLogVO.class));
        verifyNoInteractions(qqUserManager, bot);
    }

    @Test
    @DisplayName("兑换产生未激活新订阅且用户已在VIP群时直接幂等激活不调用applyJoin")
    void vipLengthAppend_inactiveSubscribeAlreadyInGroup_shouldActivateDirectly() {
        stubPayExchangeWithNewInactiveSubscribe();
        when(qqUserManager.getGroupQqIdList(VIP_GROUP_ID)).thenReturn(List.of(5001L, 7001L));
        when(qqUserManager.getGroupQqIdList(NOTICE_GROUP_ID)).thenReturn(List.of());

        manager.vipLengthAppend();

        ArgumentCaptor<VipSubscribeDO> updateCaptor = ArgumentCaptor.forClass(VipSubscribeDO.class);
        verify(subscribeDao).updateById(updateCaptor.capture());
        assertEquals(TODAY, updateCaptor.getValue().getStartDate());
        assertEquals(TODAY.plusDays(31), updateCaptor.getValue().getEndDate());
        verifyNoInteractions(bot);
    }

    @Test
    @DisplayName("兑换产生未激活新订阅且用户未入群时兜底调用一次applyJoin且null响应不NPE")
    void vipLengthAppend_inactiveSubscribeNotInGroup_shouldFallbackApplyJoinSafely() {
        stubPayExchangeWithNewInactiveSubscribe();
        when(qqUserManager.getGroupQqIdList(VIP_GROUP_ID)).thenReturn(List.of());
        when(qqUserManager.getGroupQqIdList(NOTICE_GROUP_ID)).thenReturn(List.of());
        when(bot.sendRequest(any(GroupSysMsgReqParam.class), eq(GroupSysMsgRec.class))).thenReturn(null);

        manager.vipLengthAppend();

        verify(bot, times(1)).sendRequest(any(GroupSysMsgReqParam.class), eq(GroupSysMsgRec.class));
        verify(subscribeDao, never()).updateById(any());
    }

    @Test
    @DisplayName("到期提醒双群分发：主群成员发主群，仅提醒群成员发提醒群，不重复@")
    void warnAndKickVipGroupMember_shouldSendWarningsToRespectiveGroupsWithoutDuplicateAt() {
        VipSubscribeDO expired = subscribe(1L, 100L, TODAY.minusDays(30), TODAY.minusDays(1), 30);
        VipSubscribeDO mainWarn = subscribe(2L, 200L, TODAY.minusDays(30), TODAY.plusDays(2), 30);
        VipSubscribeDO noticeOnlyWarn = subscribe(3L, 300L, TODAY.minusDays(30), TODAY.plusDays(3), 30);
        stubWarnQuery(List.of(expired, mainWarn, noticeOnlyWarn));
        when(qqUserManager.getGroupQqIdList(VIP_GROUP_ID)).thenReturn(List.of(100L, 200L));
        when(qqUserManager.getGroupQqIdList(NOTICE_GROUP_ID)).thenReturn(List.of(100L, 200L, 300L));
        when(bot.sendRequest(any(), eq(String.class))).thenReturn(ResponseEntity.ok("ok"));

        manager.warnAndKickVipGroupMember();

        ArgumentCaptor<BotHttpReqParam> captor = ArgumentCaptor.forClass(BotHttpReqParam.class);
        verify(bot, times(4)).sendRequest(captor.capture(), eq(String.class));
        List<BotHttpReqParam> params = captor.getAllValues();

        List<KickGroupMemberReqParam> kickParams = params.stream()
                .filter(KickGroupMemberReqParam.class::isInstance)
                .map(KickGroupMemberReqParam.class::cast)
                .toList();
        assertEquals(2, kickParams.size());
        List<String> kickBodies = kickParams.stream().map(p -> JsonUtils.objToJson(p.body())).toList();
        assertTrue(kickBodies.stream().anyMatch(b -> b.contains("\"group_id\":\"1001\"")
                && b.contains("\"user_id\":\"100\"")));
        assertTrue(kickBodies.stream().anyMatch(b -> b.contains("\"group_id\":\"1002\"")
                && b.contains("\"user_id\":\"100\"")));

        List<GroupMsgReqParam> msgParams = params.stream()
                .filter(p -> "/send_group_msg".equals(p.uri()))
                .map(p -> (GroupMsgReqParam) p.body())
                .toList();
        assertEquals(2, msgParams.size());
        Map<Long, List<Long>> atByGroup = msgParams.stream()
                .collect(Collectors.toMap(GroupMsgReqParam::getGroupId, this::extractAtQqList));
        assertEquals(List.of(200L), atByGroup.get(VIP_GROUP_ID));
        assertEquals(List.of(300L), atByGroup.get(NOTICE_GROUP_ID));

        verify(subscribeDao, times(1)).removeById(1L);
        verify(subscribeDao, never()).removeById(2L);
        verify(subscribeDao, never()).removeById(3L);
    }

    /**
     * 从群消息参数中提取被@的QQ列表。
     *
     * @param param 群消息请求参数
     * @return 被@的QQ号列表
     */
    private List<Long> extractAtQqList(GroupMsgReqParam param) {
        return param.getMessage().stream()
                .map(QqMsgParam::getData)
                .filter(AtMsgData.class::isInstance)
                .map(data -> ((AtMsgData) data).qq())
                .toList();
    }

    /**
     * 构造测试用VIP订阅记录。
     *
     * @param id        订阅ID
     * @param qqId      QQ号
     * @param startDate 起始日期
     * @param endDate   结束日期
     * @param length    订阅时长
     * @return VIP订阅记录
     */
    private VipSubscribeDO subscribe(long id, long qqId, LocalDate startDate, LocalDate endDate, int length) {
        VipSubscribeDO subscribe = new VipSubscribeDO();
        subscribe.setId(id);
        subscribe.setUserId(1000L + id);
        subscribe.setQqId(qqId);
        subscribe.setStartDate(startDate);
        subscribe.setEndDate(endDate);
        subscribe.setSubscribeLength(length);
        return subscribe;
    }

    /**
     * 构造群加群请求事件。
     *
     * @param groupId 群号
     * @param userId  申请QQ号
     * @param subType 请求子类型
     * @param flag    请求Flag
     * @return 群加群请求事件
     */
    private QqGroupRequestEvent requestEvent(long groupId, long userId, String subType, String flag) {
        QqGroupRequestEvent event = new QqGroupRequestEvent();
        event.setPostType("request");
        event.setRequestType("group");
        event.setSubType(subType);
        event.setGroupId(groupId);
        event.setUserId(userId);
        event.setFlag(flag);
        return event;
    }

    /**
     * 构造群成员增减通知事件。
     *
     * @param noticeType 通知类型
     * @param subType    通知子类型
     * @param groupId    群号
     * @param userId     成员QQ号
     * @return 群成员增减通知事件
     */
    private QqGroupMemberNoticeEvent noticeEvent(String noticeType, String subType, long groupId, long userId) {
        QqGroupMemberNoticeEvent event = new QqGroupMemberNoticeEvent();
        event.setPostType("notice");
        event.setNoticeType(noticeType);
        event.setSubType(subType);
        event.setGroupId(groupId);
        event.setUserId(userId);
        return event;
    }

    /**
     * 构造群成员响应。
     *
     * @param qqIds 群成员QQ号
     * @return 群成员响应
     */
    private GroupMemberRec memberRec(long... qqIds) {
        GroupMemberRec rec = new GroupMemberRec();
        List<GroupMemberDataRec> dataList = new ArrayList<>();
        for (long qqId : qqIds) {
            GroupMemberDataRec data = new GroupMemberDataRec();
            data.setUserId(qqId);
            dataList.add(data);
        }
        rec.setData(dataList);
        return rec;
    }

    /**
     * 按QQ号查询订阅时返回指定结果序列。
     *
     * @param firstResult  第一次查询结果
     * @param secondResult 第二次查询结果
     */
    @SuppressWarnings("unchecked")
    private void stubSubscribeQuery(List<VipSubscribeDO> firstResult, List<VipSubscribeDO> secondResult) {
        LambdaQueryChainWrapper<VipSubscribeDO> wrapper = mock(LambdaQueryChainWrapper.class);
        when(subscribeDao.lambdaQuery()).thenReturn(wrapper);
        when(wrapper.eq(any(), any())).thenReturn(wrapper);
        when(wrapper.list()).thenReturn(firstResult, secondResult);
    }

    /**
     * 按QQ号查询订阅时始终返回指定结果。
     *
     * @param result 查询结果
     */
    private void stubSubscribeQuery(List<VipSubscribeDO> result) {
        stubSubscribeQuery(result, result);
    }

    /**
     * 模拟支付同步拉取不到支付记录且没有待兑换记录。
     */
    @SuppressWarnings("unchecked")
    private void stubPaySyncEmptyResult() {
        when(settingDao.querySettingValue(SettingConstants.KEY_ITEM_RECEIVE_LOG_LOAD))
                .thenReturn("2026-12-29 00:00:00");
        when(tornApi.sendRequest(any(TornUserLogDTO.class), any(TornApiKeyDO.class), eq(TornUserLogVO.class)))
                .thenReturn(null);
        stubEmptyPayRecordQuery();
    }

    /**
     * 模拟待兑换支付记录查询返回空列表。
     */
    @SuppressWarnings("unchecked")
    private void stubEmptyPayRecordQuery() {
        LambdaQueryChainWrapper<VipPayRecordDO> payWrapper = mock(LambdaQueryChainWrapper.class);
        when(payRecordDao.lambdaQuery()).thenReturn(payWrapper);
        when(payWrapper.eq(any(), any())).thenReturn(payWrapper);
        when(payWrapper.gt(any(), any())).thenReturn(payWrapper);
        when(payWrapper.isNotNull(any())).thenReturn(payWrapper);
        when(payWrapper.orderByAsc(any(SFunction.class))).thenReturn(payWrapper);
        when(payWrapper.list()).thenReturn(List.of());
    }

    /**
     * 模拟一次兑换产生新的未激活订阅。
     */
    @SuppressWarnings("unchecked")
    private void stubPayExchangeWithNewInactiveSubscribe() {
        when(settingDao.querySettingValue(SettingConstants.KEY_ITEM_RECEIVE_LOG_LOAD))
                .thenReturn("2026-12-29 00:00:00");
        when(tornApi.sendRequest(any(TornUserLogDTO.class), any(TornApiKeyDO.class), eq(TornUserLogVO.class)))
                .thenReturn(null);
        VipPayRecordDO payRecord = new VipPayRecordDO();
        payRecord.setId(10L);
        payRecord.setUserId(1L);
        payRecord.setQqId(5001L);
        payRecord.setItemId(206);
        payRecord.setRemainQty(2);
        payRecord.setLogTime(NOW.minusDays(1));
        LambdaQueryChainWrapper<VipPayRecordDO> payWrapper = mock(LambdaQueryChainWrapper.class);
        when(payRecordDao.lambdaQuery()).thenReturn(payWrapper);
        when(payWrapper.eq(any(), any())).thenReturn(payWrapper);
        when(payWrapper.gt(any(), any())).thenReturn(payWrapper);
        when(payWrapper.isNotNull(any())).thenReturn(payWrapper);
        when(payWrapper.orderByAsc(any(SFunction.class))).thenReturn(payWrapper);
        when(payWrapper.list()).thenReturn(List.of(payRecord));
        when(payRecordDao.updateBatchById(anyList())).thenReturn(true);

        LambdaQueryChainWrapper<VipSubscribeDO> subWrapper = mock(LambdaQueryChainWrapper.class);
        when(subscribeDao.lambdaQuery()).thenReturn(subWrapper);
        when(subWrapper.in(any(), anyCollection())).thenReturn(subWrapper);
        when(subWrapper.list()).thenReturn(List.of());
        TornUserDO user = new TornUserDO();
        user.setId(1L);
        user.setQqId(5001L);
        when(userManager.getUserById(1L)).thenReturn(user);
    }

    /**
     * 模拟lambdaUpdate链式更新并返回Mock包装器。
     *
     * @return 更新包装器Mock
     */
    @SuppressWarnings("unchecked")
    private LambdaUpdateChainWrapper<VipSubscribeDO> stubUpdateWrapper() {
        LambdaUpdateChainWrapper<VipSubscribeDO> wrapper = mock(LambdaUpdateChainWrapper.class);
        when(subscribeDao.lambdaUpdate()).thenReturn(wrapper);
        when(wrapper.set(any(), nullable(Object.class))).thenReturn(wrapper);
        when(wrapper.eq(any(), any())).thenReturn(wrapper);
        when(wrapper.update()).thenReturn(true);
        return wrapper;
    }

    /**
     * 模拟到期查询返回指定订阅列表。
     *
     * @param result 查询结果
     */
    @SuppressWarnings("unchecked")
    private void stubWarnQuery(List<VipSubscribeDO> result) {
        LambdaQueryChainWrapper<VipSubscribeDO> wrapper = mock(LambdaQueryChainWrapper.class);
        when(subscribeDao.lambdaQuery()).thenReturn(wrapper);
        when(wrapper.lt(any(), any())).thenReturn(wrapper);
        when(wrapper.list()).thenReturn(result);
    }

    /**
     * 可控制当前时间的VipSubscribeManager测试子类。
     */
    private static class TestableVipSubscribeManager extends VipSubscribeManager {
        private LocalDateTime now;

        /**
         * 构造测试子类。
         *
         * @param bot             机器人客户端
         * @param tornApi         Torn API客户端
         * @param userManager     Torn用户管理器
         * @param qqUserManager   QQ用户管理器
         * @param subscribeDao    VIP订阅DAO
         * @param payRecordDao    VIP支付记录DAO
         * @param settingDao      系统设置DAO
         * @param projectProperty 项目属性
         * @param now             固定当前时间
         */
        TestableVipSubscribeManager(Bot bot, TornApi tornApi, TornUserManager userManager,
                                    TornQqUserManager qqUserManager, VipSubscribeDAO subscribeDao,
                                    VipPayRecordDAO payRecordDao, SysSettingDAO settingDao,
                                    ProjectProperty projectProperty, LocalDateTime now) {
            super(bot, tornApi, userManager, qqUserManager, subscribeDao, payRecordDao, settingDao, projectProperty);
            this.now = now;
        }

        /**
         * 修改测试当前时间。
         *
         * @param now 新的当前时间
         */
        void setNow(LocalDateTime now) {
            this.now = now;
        }

        @Override
        protected LocalDateTime currentDateTime() {
            return now;
        }

        @Override
        protected long currentTimeMillis() {
            return now.atZone(DateTimeUtils.DEFAULT_ZONE).toInstant().toEpochMilli();
        }
    }
}
