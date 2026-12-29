package pn.torn.goldeneye.napcat.send;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpMethod;
import org.springframework.util.StringUtils;
import pn.torn.goldeneye.base.bot.BotHttpReqParam;

/**
 * 审批加入群聊请求参数
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.01.29
 */
public class AuditJoinGroupReqParam implements BotHttpReqParam {
    /**
     * 请求Flag
     */
    private final String flag;
    /**
     * 请求子类型
     */
    private final String subType;

    /**
     * 兼容按请求ID审批历史加群申请的构造方式。
     *
     * @param reqId 请求ID
     */
    public AuditJoinGroupReqParam(long reqId) {
        this(String.valueOf(reqId), "add");
    }

    /**
     * 按事件Flag和请求子类型审批加群申请。
     *
     * @param flag    加群请求的Flag
     * @param subType 请求子类型，为空时默认使用add
     */
    public AuditJoinGroupReqParam(String flag, String subType) {
        this.flag = flag;
        this.subType = subType;
    }

    @Override
    public HttpMethod method() {
        return HttpMethod.POST;
    }

    @Override
    public String uri() {
        return "/set_group_add_request";
    }

    @Override
    public Object body() {
        String effectiveSubType = StringUtils.hasText(this.subType) ? this.subType : "add";
        return new AuditGroupMemberBody(this.flag, effectiveSubType, true);
    }

    @AllArgsConstructor
    @Getter
    private static class AuditGroupMemberBody {
        /**
         * 请求Flag
         */
        @JsonProperty("flag")
        private String flag;
        /**
         * 请求子类型
         */
        @JsonProperty("sub_type")
        private String subType;
        /**
         * 是否同意
         */
        @JsonProperty("approve")
        private Boolean approve;
    }
}
