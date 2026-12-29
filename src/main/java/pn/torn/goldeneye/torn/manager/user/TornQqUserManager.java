package pn.torn.goldeneye.torn.manager.user;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;
import pn.torn.goldeneye.base.bot.Bot;
import pn.torn.goldeneye.napcat.receive.member.GroupMemberDataRec;
import pn.torn.goldeneye.napcat.receive.member.GroupMemberRec;
import pn.torn.goldeneye.napcat.send.GroupMemberReqParam;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * QQ用户公共逻辑层
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.05.13
 */
@Component
@RequiredArgsConstructor
public class TornQqUserManager {
    private static final long GROUP_MEMBER_CACHE_TTL_MILLIS = 15L * 60L * 1000L;

    private final Bot bot;
    private final ConcurrentHashMap<Long, CachedGroupMembers> memberCache = new ConcurrentHashMap<>();

    /**
     * 获取群成员QQ号列表，优先命中15分钟本地缓存。
     *
     * @param groupId 群聊ID
     * @return 群成员QQ号列表，请求失败或群为空时返回空列表
     */
    public List<Long> getGroupQqIdList(long groupId) {
        long now = currentTimeMillis();
        CachedGroupMembers cached = memberCache.get(groupId);
        if (cached != null && cached.expireAt() > now) {
            return cached.qqIds();
        }

        List<GroupMemberDataRec> memberList = fetchGroupMemberList(groupId, false);
        if (CollectionUtils.isEmpty(memberList)) {
            return List.of();
        }
        List<Long> qqIds = extractQqIds(memberList);
        if (qqIds.isEmpty()) {
            return List.of();
        }
        memberCache.put(groupId, new CachedGroupMembers(qqIds, now + GROUP_MEMBER_CACHE_TTL_MILLIS));
        return qqIds;
    }

    /**
     * 获取群成员列表，使用NapCat缓存。
     *
     * @param groupId 群聊ID
     * @return 群成员列表，请求失败时返回空列表
     */
    public List<GroupMemberDataRec> getGroupMemberList(long groupId) {
        return fetchGroupMemberList(groupId, false);
    }

    /**
     * 强制刷新群成员列表并同步更新本地QQ号缓存，用于每日群名片同步等需要最新数据的场景。
     *
     * @param groupId 群聊ID
     * @return 最新的群成员列表，请求失败时返回空列表
     */
    public List<GroupMemberDataRec> refreshGroupMemberList(long groupId) {
        List<GroupMemberDataRec> memberList = fetchGroupMemberList(groupId, true);
        if (CollectionUtils.isEmpty(memberList)) {
            return memberList;
        }
        List<Long> qqIds = extractQqIds(memberList);
        if (!qqIds.isEmpty()) {
            memberCache.put(groupId, new CachedGroupMembers(qqIds, currentTimeMillis() + GROUP_MEMBER_CACHE_TTL_MILLIS));
        }
        return memberList;
    }

    /**
     * 在群成员缓存未过期且不包含该QQ号时，将成员加入缓存。
     *
     * @param groupId 群聊ID
     * @param qqId    进群成员QQ号
     */
    public void addCachedMember(long groupId, long qqId) {
        long now = currentTimeMillis();
        memberCache.computeIfPresent(groupId, (key, cached) -> {
            if (cached.expireAt() <= now) {
                return null;
            }
            if (cached.qqIds().contains(qqId)) {
                return cached;
            }
            List<Long> updatedQqIds = new ArrayList<>(cached.qqIds());
            updatedQqIds.add(qqId);
            return new CachedGroupMembers(List.copyOf(updatedQqIds), cached.expireAt());
        });
    }

    /**
     * 在群成员缓存未过期且包含该QQ号时，将成员从缓存移除。
     *
     * @param groupId 群聊ID
     * @param qqId    退群成员QQ号
     */
    public void removeCachedMember(long groupId, long qqId) {
        long now = currentTimeMillis();
        memberCache.computeIfPresent(groupId, (key, cached) -> {
            if (cached.expireAt() <= now) {
                return null;
            }
            if (!cached.qqIds().contains(qqId)) {
                return cached;
            }
            List<Long> updatedQqIds = new ArrayList<>(cached.qqIds());
            updatedQqIds.removeIf(id -> id.equals(qqId));
            if (updatedQqIds.isEmpty()) {
                return null;
            }
            return new CachedGroupMembers(List.copyOf(updatedQqIds), cached.expireAt());
        });
    }

    /**
     * 请求NapCat群成员列表，严格防御空响应。
     *
     * @param groupId 群聊ID
     * @param noCache 是否绕过NapCat缓存
     * @return 群成员列表，响应为空或失败时返回空列表
     */
    private List<GroupMemberDataRec> fetchGroupMemberList(long groupId, boolean noCache) {
        ResponseEntity<GroupMemberRec> resp = bot.sendRequest(
                new GroupMemberReqParam(groupId, noCache), GroupMemberRec.class);
        if (resp == null || resp.getBody() == null || resp.getBody().getData() == null) {
            return List.of();
        }
        return resp.getBody().getData();
    }

    /**
     * 从群成员列表中提取去重后的QQ号不可变列表。
     *
     * @param memberList 群成员列表
     * @return 去重后的QQ号不可变列表
     */
    private List<Long> extractQqIds(List<GroupMemberDataRec> memberList) {
        return memberList.stream()
                .map(GroupMemberDataRec::getUserId)
                .distinct()
                .toList();
    }

    /**
     * 获取当前毫秒时间戳，供缓存过期判断使用。
     *
     * @return 当前毫秒时间戳
     */
    protected long currentTimeMillis() {
        return System.currentTimeMillis();
    }

    /**
     * 群成员QQ号缓存项。
     *
     * @param qqIds    不可变成员QQ号列表
     * @param expireAt 过期时间戳（毫秒）
     */
    private record CachedGroupMembers(
            List<Long> qqIds,
            long expireAt) {
    }
}
