package pn.torn.goldeneye.configuration.socket.dispatch;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;
import pn.torn.goldeneye.configuration.socket.handler.GroupMessageHandler;
import pn.torn.goldeneye.configuration.socket.handler.PrivateMessageHandler;
import pn.torn.goldeneye.configuration.socket.service.BlockedWordService;
import pn.torn.goldeneye.napcat.receive.event.QqGroupMemberNoticeEvent;
import pn.torn.goldeneye.napcat.receive.event.QqGroupRequestEvent;
import pn.torn.goldeneye.napcat.receive.msg.QqRecMsg;
import pn.torn.goldeneye.napcat.receive.parser.QqCommandMessage;
import pn.torn.goldeneye.napcat.receive.parser.QqCommandMessageParser;
import pn.torn.goldeneye.torn.manager.setting.TornSettingFactionManager;
import pn.torn.goldeneye.torn.manager.user.TornQqUserManager;
import pn.torn.goldeneye.torn.manager.vip.VipSubscribeManager;
import pn.torn.goldeneye.torn.model.faction.TornFactionBO;
import pn.torn.goldeneye.utils.JsonUtils;

/**
 * 机器人消息调度器
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.05.20
 */
@Component
@RequiredArgsConstructor
public class BotMessageDispatcher {
    private final TornSettingFactionManager factionManager;
    private final BlockedWordService blockedWordService;
    private final GroupMessageHandler groupMessageHandler;
    private final PrivateMessageHandler privateMessageHandler;
    private final TornQqUserManager qqUserManager;
    private final VipSubscribeManager vipSubscribeManager;

    /**
     * 分发原始消息，优先处理群加群请求和群成员增减事件，其余按群聊/私聊消息分发。
     *
     * @param rawMessage NapCat上报的原始JSON消息
     */
    public void dispatch(String rawMessage) {
        if (rawMessage == null) {
            return;
        }
        if (handleEventMessage(rawMessage)) {
            return;
        }

        boolean isGroupMessage = rawMessage.contains("\"message_type\":\"group\"");
        boolean isPrivateMessage = rawMessage.contains("\"message_type\":\"private\"");

        if (!isGroupMessage && !isPrivateMessage) {
            return;
        }

        QqRecMsg msg = JsonUtils.jsonToObj(rawMessage, QqRecMsg.class);
        if (msg == null || CollectionUtils.isEmpty(msg.getMessage())) {
            return;
        }

        TornFactionBO faction = isGroupMessage ? factionManager.getByGroup(msg.getGroupId()) : null;
        if (isGroupMessage && blockedWordService.handleBlockedWords(msg, faction)) {
            return;
        }

        QqCommandMessage commandMessage = QqCommandMessageParser.parse(msg);
        if (commandMessage == null) {
            return;
        }

        String[] msgArray = commandMessage.commandText().split("#", 3);
        if (msgArray.length < 2) {
            return;
        }
        // QQ客户端会在at卡片后自动补一个空格，at后跟参数时该空格落在命令段内部，
        // 解析层的整体trim无法去除，此处对命令段单独trim
        msgArray[1] = msgArray[1].trim();

        if (isGroupMessage) {
            groupMessageHandler.handle(msg, msgArray, commandMessage.atMarker(), faction);
        } else {
            privateMessageHandler.handle(msg, msgArray, commandMessage.atMarker());
        }
    }

    /**
     * 处理OneBot事件类型消息。
     *
     * @param rawMessage NapCat上报的原始JSON消息
     * @return true表示已作为事件处理，false表示不是事件消息需继续按普通消息分发
     */
    private boolean handleEventMessage(String rawMessage) {
        JsonNode postTypeNode = JsonUtils.getNode(rawMessage, "post_type");
        if (postTypeNode == null || !postTypeNode.isTextual()) {
            return false;
        }
        String postType = postTypeNode.asText();
        if ("request".equals(postType)) {
            handleGroupRequestEvent(rawMessage);
            return true;
        }
        if ("notice".equals(postType)) {
            handleGroupNoticeEvent(rawMessage);
            return true;
        }
        return false;
    }

    /**
     * 处理群加群请求事件。
     *
     * @param rawMessage NapCat上报的原始JSON消息
     */
    private void handleGroupRequestEvent(String rawMessage) {
        QqGroupRequestEvent event = JsonUtils.jsonToObj(rawMessage, QqGroupRequestEvent.class);
        if (event == null || !"group".equals(event.getRequestType())) {
            return;
        }
        vipSubscribeManager.handleGroupJoinRequest(event);
    }

    /**
     * 处理群成员增减通知事件，先同步本地群成员缓存再交由VIP订阅逻辑处理。
     *
     * @param rawMessage NapCat上报的原始JSON消息
     */
    private void handleGroupNoticeEvent(String rawMessage) {
        QqGroupMemberNoticeEvent event = JsonUtils.jsonToObj(rawMessage, QqGroupMemberNoticeEvent.class);
        if (event == null) {
            return;
        }
        if ("group_increase".equals(event.getNoticeType())) {
            qqUserManager.addCachedMember(event.getGroupId(), event.getUserId());
        } else if ("group_decrease".equals(event.getNoticeType())) {
            qqUserManager.removeCachedMember(event.getGroupId(), event.getUserId());
        } else {
            return;
        }
        vipSubscribeManager.handleGroupMemberNotice(event);
    }
}
