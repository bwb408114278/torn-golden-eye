package pn.torn.goldeneye.configuration.socket.dispatch;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import pn.torn.goldeneye.configuration.socket.handler.GroupMessageHandler;
import pn.torn.goldeneye.configuration.socket.handler.PrivateMessageHandler;
import pn.torn.goldeneye.configuration.socket.service.BlockedWordService;
import pn.torn.goldeneye.napcat.receive.event.QqGroupMemberNoticeEvent;
import pn.torn.goldeneye.napcat.receive.event.QqGroupRequestEvent;
import pn.torn.goldeneye.napcat.receive.msg.QqRecMsg;
import pn.torn.goldeneye.napcat.receive.parser.QqCommandMessage;
import pn.torn.goldeneye.repository.model.setting.TornSettingFactionDO;
import pn.torn.goldeneye.torn.manager.setting.TornSettingFactionManager;
import pn.torn.goldeneye.torn.manager.user.TornQqUserManager;
import pn.torn.goldeneye.torn.manager.vip.VipSubscribeManager;
import pn.torn.goldeneye.torn.model.faction.TornFactionBO;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 机器人消息调度器 at 命令识别测试。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.08.21
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("BotMessageDispatcher at 命令识别测试")
class BotMessageDispatcherTest {

    @Mock
    private TornSettingFactionManager factionManager;
    @Mock
    private BlockedWordService blockedWordService;
    @Mock
    private GroupMessageHandler groupMessageHandler;
    @Mock
    private PrivateMessageHandler privateMessageHandler;
    @Mock
    private TornQqUserManager qqUserManager;
    @Mock
    private VipSubscribeManager vipSubscribeManager;

    @Test
    @DisplayName("真实 text + at + text(空格) 群消息识别为命令并传递 at 标记")
    void dispatch_groupTextAtSpace_shouldPassAtMarkerToGroupHandler() {
        BotMessageDispatcher dispatcher = new BotMessageDispatcher(
                factionManager, blockedWordService, groupMessageHandler, privateMessageHandler,
                qqUserManager, vipSubscribeManager);
        when(factionManager.getByGroup(111L)).thenReturn(new TornFactionBO(new TornSettingFactionDO()));
        when(blockedWordService.handleBlockedWords(any(), any())).thenReturn(false);

        dispatcher.dispatch("""
                {
                  "message_type":"group",
                  "group_id": 111,
                  "user_id": 999,
                  "raw_message": "g#战力增长#[CQ:at,qq=12345] ",
                  "message": [
                    {"type": "text", "data": {"text": "g#战力增长#"}},
                    {"type": "at", "data": {"qq": "12345"}},
                    {"type": "text", "data": {"text": " "}}
                  ],
                  "message_format": "array"
                }
                """);

        ArgumentCaptor<QqRecMsg> msgCaptor = ArgumentCaptor.forClass(QqRecMsg.class);
        ArgumentCaptor<String[]> arrayCaptor = ArgumentCaptor.forClass(String[].class);
        verify(groupMessageHandler).handle(msgCaptor.capture(), arrayCaptor.capture(),
                eq(QqCommandMessage.buildAtMarker(12345L)), any());
        assertArrayEquals(new String[]{"g", "战力增长", ""}, arrayCaptor.getValue());
        assertEquals(111L, msgCaptor.getValue().getGroupId());
    }

    @Test
    @DisplayName("纯文本群命令仍按原参数传递且 at 标记为空")
    void dispatch_groupPureText_shouldPassEmptyAtMarker() {
        BotMessageDispatcher dispatcher = new BotMessageDispatcher(
                factionManager, blockedWordService, groupMessageHandler, privateMessageHandler,
                qqUserManager, vipSubscribeManager);
        when(factionManager.getByGroup(222L)).thenReturn(new TornFactionBO(new TornSettingFactionDO()));
        when(blockedWordService.handleBlockedWords(any(), any())).thenReturn(false);

        dispatcher.dispatch("""
                {
                  "message_type":"group",
                  "group_id": 222,
                  "user_id": 999,
                  "raw_message": "g#战力增长#12345",
                  "message": [
                    {"type": "text", "data": {"text": "g#战力增长#12345"}}
                  ],
                  "message_format": "array"
                }
                """);

        ArgumentCaptor<String[]> arrayCaptor = ArgumentCaptor.forClass(String[].class);
        verify(groupMessageHandler).handle(any(), arrayCaptor.capture(), eq(""), any());
        assertArrayEquals(new String[]{"g", "战力增长", "12345"}, arrayCaptor.getValue());
    }

    @Test
    @DisplayName("真实 text + at 私聊消息识别为命令并传递 at 标记")
    void dispatch_privateTextAt_shouldPassAtMarkerToPrivateHandler() {
        BotMessageDispatcher dispatcher = new BotMessageDispatcher(
                factionManager, blockedWordService, groupMessageHandler, privateMessageHandler,
                qqUserManager, vipSubscribeManager);

        dispatcher.dispatch("""
                {
                  "message_type":"private",
                  "user_id": 999,
                  "raw_message": "g#战力增长#[CQ:at,qq=12345] ",
                  "message": [
                    {"type": "text", "data": {"text": "g#战力增长#"}},
                    {"type": "at", "data": {"qq": "12345"}},
                    {"type": "text", "data": {"text": " "}}
                  ],
                  "message_format": "array"
                }
                """);

        ArgumentCaptor<String[]> arrayCaptor = ArgumentCaptor.forClass(String[].class);
        verify(privateMessageHandler).handle(any(), arrayCaptor.capture(), eq(QqCommandMessage.buildAtMarker(12345L)));
        assertArrayEquals(new String[]{"g", "战力增长", ""}, arrayCaptor.getValue());
    }

    @Test
    @DisplayName("群消息多个 at 生成非法标记并原样传递给 handler 不丢弃")
    void dispatch_groupMultipleAt_shouldPassInvalidMarkerToGroupHandler() {
        BotMessageDispatcher dispatcher = new BotMessageDispatcher(
                factionManager, blockedWordService, groupMessageHandler, privateMessageHandler,
                qqUserManager, vipSubscribeManager);
        when(factionManager.getByGroup(333L)).thenReturn(new TornFactionBO(new TornSettingFactionDO()));
        when(blockedWordService.handleBlockedWords(any(), any())).thenReturn(false);

        dispatcher.dispatch("""
                {
                  "message_type":"group",
                  "group_id": 333,
                  "user_id": 999,
                  "raw_message": "g#战力增长#[CQ:at,qq=12345][CQ:at,qq=67890] ",
                  "message": [
                    {"type": "text", "data": {"text": "g#战力增长#"}},
                    {"type": "at", "data": {"qq": "12345"}},
                    {"type": "at", "data": {"qq": "67890"}}
                  ],
                  "message_format": "array"
                }
                """);

        verify(groupMessageHandler).handle(any(), any(), eq(QqCommandMessage.INVALID_AT_MARKER), any());
    }

    @Test
    @DisplayName("request.group 事件路由到 VIP 加群请求处理")
    void dispatch_groupRequestEvent_shouldRouteToVipSubscribeManager() {
        BotMessageDispatcher dispatcher = new BotMessageDispatcher(
                factionManager, blockedWordService, groupMessageHandler, privateMessageHandler,
                qqUserManager, vipSubscribeManager);

        dispatcher.dispatch("""
                {
                  "post_type":"request",
                  "request_type":"group",
                  "sub_type":"add",
                  "group_id": 1001,
                  "user_id": 5001,
                  "comment": "vip",
                  "flag": "flag-123"
                }
                """);

        ArgumentCaptor<QqGroupRequestEvent> captor = ArgumentCaptor.forClass(QqGroupRequestEvent.class);
        verify(vipSubscribeManager).handleGroupJoinRequest(captor.capture());
        assertEquals(1001L, captor.getValue().getGroupId());
        assertEquals(5001L, captor.getValue().getUserId());
        assertEquals("add", captor.getValue().getSubType());
        assertEquals("flag-123", captor.getValue().getFlag());
        verifyNoInteractions(groupMessageHandler, privateMessageHandler);
    }

    @Test
    @DisplayName("notice.group_increase 事件先同步成员缓存再处理进群")
    void dispatch_groupIncreaseNotice_shouldSyncCacheThenHandleNotice() {
        BotMessageDispatcher dispatcher = new BotMessageDispatcher(
                factionManager, blockedWordService, groupMessageHandler, privateMessageHandler,
                qqUserManager, vipSubscribeManager);

        dispatcher.dispatch("""
                {
                  "post_type":"notice",
                  "notice_type":"group_increase",
                  "sub_type":"approve",
                  "group_id": 1001,
                  "user_id": 5001,
                  "operator_id": 9001
                }
                """);

        InOrder order = inOrder(qqUserManager, vipSubscribeManager);
        order.verify(qqUserManager).addCachedMember(1001L, 5001L);
        ArgumentCaptor<QqGroupMemberNoticeEvent> captor = ArgumentCaptor.forClass(QqGroupMemberNoticeEvent.class);
        order.verify(vipSubscribeManager).handleGroupMemberNotice(captor.capture());
        assertEquals("group_increase", captor.getValue().getNoticeType());
        assertEquals(1001L, captor.getValue().getGroupId());
        assertEquals(5001L, captor.getValue().getUserId());
        verifyNoInteractions(groupMessageHandler, privateMessageHandler);
    }

    @Test
    @DisplayName("notice.group_decrease 事件先移除成员缓存再处理退群")
    void dispatch_groupDecreaseNotice_shouldSyncCacheThenHandleNotice() {
        BotMessageDispatcher dispatcher = new BotMessageDispatcher(
                factionManager, blockedWordService, groupMessageHandler, privateMessageHandler,
                qqUserManager, vipSubscribeManager);

        dispatcher.dispatch("""
                {
                  "post_type":"notice",
                  "notice_type":"group_decrease",
                  "sub_type":"leave",
                  "group_id": 1002,
                  "user_id": 5001,
                  "operator_id": 5001
                }
                """);

        InOrder order = inOrder(qqUserManager, vipSubscribeManager);
        order.verify(qqUserManager).removeCachedMember(1002L, 5001L);
        ArgumentCaptor<QqGroupMemberNoticeEvent> captor = ArgumentCaptor.forClass(QqGroupMemberNoticeEvent.class);
        order.verify(vipSubscribeManager).handleGroupMemberNotice(captor.capture());
        assertEquals("group_decrease", captor.getValue().getNoticeType());
        assertEquals("leave", captor.getValue().getSubType());
        assertEquals(1002L, captor.getValue().getGroupId());
        assertEquals(5001L, captor.getValue().getUserId());
        verifyNoInteractions(groupMessageHandler, privateMessageHandler);
    }
}
