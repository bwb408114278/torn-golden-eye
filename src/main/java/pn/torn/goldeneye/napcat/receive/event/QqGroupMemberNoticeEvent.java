package pn.torn.goldeneye.napcat.receive.event;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

/**
 * OneBot 11 群成员增减通知事件。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.29
 */
@Data
public class QqGroupMemberNoticeEvent {
    /**
     * 上报类型，固定为notice。
     */
    @JsonProperty("post_type")
    private String postType;
    /**
     * 通知类型，群成员增加为group_increase、减少为group_decrease。
     */
    @JsonProperty("notice_type")
    private String noticeType;
    /**
     * 通知子类型，如leave、kick、kick_me。
     */
    @JsonProperty("sub_type")
    private String subType;
    /**
     * 群号。
     */
    @JsonProperty("group_id")
    private long groupId;
    /**
     * 发生变动的群成员QQ号。
     */
    @JsonProperty("user_id")
    private long userId;
    /**
     * 操作者QQ号，主动退群时可能与user_id相同。
     */
    @JsonProperty("operator_id")
    private long operatorId;
}
