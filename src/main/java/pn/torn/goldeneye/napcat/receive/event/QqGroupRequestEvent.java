package pn.torn.goldeneye.napcat.receive.event;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

/**
 * OneBot 11 群加群请求事件。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.29
 */
@Data
public class QqGroupRequestEvent {
    /**
     * 上报类型，固定为request。
     */
    @JsonProperty("post_type")
    private String postType;
    /**
     * 请求类型，群请求时为group。
     */
    @JsonProperty("request_type")
    private String requestType;
    /**
     * 请求子类型，add为加群申请、invite为邀请入群。
     */
    @JsonProperty("sub_type")
    private String subType;
    /**
     * 群号。
     */
    @JsonProperty("group_id")
    private long groupId;
    /**
     * 申请入群的QQ号。
     */
    @JsonProperty("user_id")
    private long userId;
    /**
     * 申请附言。
     */
    @JsonProperty("comment")
    private String comment;
    /**
     * 审批该请求时使用的Flag。
     */
    @JsonProperty("flag")
    private String flag;
}
