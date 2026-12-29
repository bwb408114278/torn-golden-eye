package pn.torn.goldeneye.napcat.send;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpMethod;
import pn.torn.goldeneye.base.bot.BotHttpReqParam;

/**
 * 获取群成员请求参数
 *
 * @author Bai
 * @version 1.10.0
 * @since 2025.07.031
 */
public class GroupMemberReqParam implements BotHttpReqParam {
    /**
     * 群聊ID
     */
    private final long groupId;
    /**
     * 是否绕过NapCat缓存直接请求腾讯服务器
     */
    private final boolean noCache;

    /**
     * 获取群成员列表请求参数。
     *
     * @param groupId 群聊ID
     * @param noCache 是否绕过NapCat缓存直接请求腾讯服务器
     */
    public GroupMemberReqParam(long groupId, boolean noCache) {
        this.groupId = groupId;
        this.noCache = noCache;
    }

    @Override
    public HttpMethod method() {
        return HttpMethod.POST;
    }

    @Override
    public String uri() {
        return "/get_group_member_list";
    }

    @Override
    public Object body() {
        return new GroupMemberBody(this.groupId, this.noCache);
    }

    @AllArgsConstructor
    @Getter
    private static class GroupMemberBody {
        /**
         * 群聊ID
         */
        @JsonProperty("group_id")
        private long groupId;
        /**
         * 是否绕过缓存
         */
        @JsonProperty("no_cache")
        private boolean noCache;
    }
}
