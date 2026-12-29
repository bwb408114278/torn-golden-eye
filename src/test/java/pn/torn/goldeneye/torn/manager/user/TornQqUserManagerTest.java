package pn.torn.goldeneye.torn.manager.user;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;
import pn.torn.goldeneye.base.bot.Bot;
import pn.torn.goldeneye.base.bot.BotHttpReqParam;
import pn.torn.goldeneye.napcat.receive.member.GroupMemberDataRec;
import pn.torn.goldeneye.napcat.receive.member.GroupMemberRec;
import pn.torn.goldeneye.napcat.send.GroupMemberReqParam;
import pn.torn.goldeneye.utils.JsonUtils;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * QQ用户群成员缓存管理测试。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.29
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("TornQqUserManager 群成员缓存测试")
class TornQqUserManagerTest {
    private static final long GROUP_ID = 1001L;

    @Mock
    private Bot bot;
    private TestableTornQqUserManager manager;

    @BeforeEach
    void setUp() {
        manager = new TestableTornQqUserManager(bot, 1_000_000L);
    }

    @Test
    @DisplayName("默认获取群成员列表使用 no_cache=false")
    void getGroupMemberList_defaultRequest_shouldUseNoCacheFalse() {
        when(bot.sendRequest(any(GroupMemberReqParam.class), eq(GroupMemberRec.class)))
                .thenReturn(ResponseEntity.ok(memberRec(11L, 22L)));

        List<GroupMemberDataRec> result = manager.getGroupMemberList(GROUP_ID);

        assertEquals(2, result.size());
        ArgumentCaptor<BotHttpReqParam> captor = ArgumentCaptor.forClass(BotHttpReqParam.class);
        verify(bot).sendRequest(captor.capture(), eq(GroupMemberRec.class));
        String bodyJson = JsonUtils.objToJson(captor.getValue().body());
        assertTrue(bodyJson.contains("\"no_cache\":false"));
        assertTrue(bodyJson.contains("\"group_id\":1001"));
    }

    @Test
    @DisplayName("15分钟缓存窗口内命中缓存，到期后重新请求")
    void getGroupQqIdList_withinTtl_shouldHitCacheAndRefreshAfterExpire() {
        when(bot.sendRequest(any(GroupMemberReqParam.class), eq(GroupMemberRec.class)))
                .thenReturn(ResponseEntity.ok(memberRec(11L, 22L)));

        assertEquals(List.of(11L, 22L), manager.getGroupQqIdList(GROUP_ID));
        manager.advance(TimeUnit.MINUTES.toMillis(14));
        assertEquals(List.of(11L, 22L), manager.getGroupQqIdList(GROUP_ID));
        verify(bot, times(1)).sendRequest(any(GroupMemberReqParam.class), eq(GroupMemberRec.class));

        manager.advance(TimeUnit.MINUTES.toMillis(1));
        assertEquals(List.of(11L, 22L), manager.getGroupQqIdList(GROUP_ID));
        verify(bot, times(2)).sendRequest(any(GroupMemberReqParam.class), eq(GroupMemberRec.class));
    }

    @Test
    @DisplayName("空响应不抛空指针且不写入缓存，恢复后重新请求成功")
    void getGroupQqIdList_emptyResponses_shouldReturnEmptyAndNotPolluteCache() {
        when(bot.sendRequest(any(GroupMemberReqParam.class), eq(GroupMemberRec.class)))
                .thenReturn(null,
                        ResponseEntity.ok(null),
                        ResponseEntity.ok(new GroupMemberRec()),
                        ResponseEntity.ok(memberRec(5L)));

        assertTrue(manager.getGroupQqIdList(GROUP_ID).isEmpty());
        assertTrue(manager.getGroupQqIdList(GROUP_ID).isEmpty());
        assertTrue(manager.getGroupQqIdList(GROUP_ID).isEmpty());
        assertEquals(List.of(5L), manager.getGroupQqIdList(GROUP_ID));
        verify(bot, times(4)).sendRequest(any(GroupMemberReqParam.class), eq(GroupMemberRec.class));
    }

    @Test
    @DisplayName("进群成员事件更新未过期缓存且重复事件不产生重复成员")
    void addCachedMember_shouldUpdateUnexpiredCacheIdempotently() {
        when(bot.sendRequest(any(GroupMemberReqParam.class), eq(GroupMemberRec.class)))
                .thenReturn(ResponseEntity.ok(memberRec(1L, 2L)));

        assertEquals(List.of(1L, 2L), manager.getGroupQqIdList(GROUP_ID));
        manager.addCachedMember(GROUP_ID, 3L);
        manager.addCachedMember(GROUP_ID, 3L);
        assertEquals(List.of(1L, 2L, 3L), manager.getGroupQqIdList(GROUP_ID));
        verify(bot, times(1)).sendRequest(any(GroupMemberReqParam.class), eq(GroupMemberRec.class));
    }

    @Test
    @DisplayName("未缓存群调用 addCachedMember 不会凭空创建缓存")
    void addCachedMember_withoutCache_shouldNotCreateCache() {
        manager.addCachedMember(GROUP_ID, 9L);
        when(bot.sendRequest(any(GroupMemberReqParam.class), eq(GroupMemberRec.class)))
                .thenReturn(ResponseEntity.ok(memberRec(8L)));

        assertEquals(List.of(8L), manager.getGroupQqIdList(GROUP_ID));
        verify(bot, times(1)).sendRequest(any(GroupMemberReqParam.class), eq(GroupMemberRec.class));
    }

    @Test
    @DisplayName("缓存过期后 addCachedMember 不更新过期缓存")
    void addCachedMember_afterExpire_shouldNotUpdateExpiredCache() {
        when(bot.sendRequest(any(GroupMemberReqParam.class), eq(GroupMemberRec.class)))
                .thenReturn(ResponseEntity.ok(memberRec(1L, 2L)), ResponseEntity.ok(memberRec(4L)));

        assertEquals(List.of(1L, 2L), manager.getGroupQqIdList(GROUP_ID));
        manager.advance(TimeUnit.MINUTES.toMillis(16));
        manager.addCachedMember(GROUP_ID, 3L);
        assertEquals(List.of(4L), manager.getGroupQqIdList(GROUP_ID));
        verify(bot, times(2)).sendRequest(any(GroupMemberReqParam.class), eq(GroupMemberRec.class));
    }

    @Test
    @DisplayName("退群成员事件从未过期缓存中移除成员")
    void removeCachedMember_shouldUpdateUnexpiredCache() {
        when(bot.sendRequest(any(GroupMemberReqParam.class), eq(GroupMemberRec.class)))
                .thenReturn(ResponseEntity.ok(memberRec(1L, 2L, 3L)));

        assertEquals(List.of(1L, 2L, 3L), manager.getGroupQqIdList(GROUP_ID));
        manager.removeCachedMember(GROUP_ID, 2L);
        manager.removeCachedMember(GROUP_ID, 99L);
        assertEquals(List.of(1L, 3L), manager.getGroupQqIdList(GROUP_ID));
        verify(bot, times(1)).sendRequest(any(GroupMemberReqParam.class), eq(GroupMemberRec.class));
    }

    @Test
    @DisplayName("缓存过期后 removeCachedMember 清理过期缓存并重新请求")
    void removeCachedMember_afterExpire_shouldClearExpiredCache() {
        when(bot.sendRequest(any(GroupMemberReqParam.class), eq(GroupMemberRec.class)))
                .thenReturn(ResponseEntity.ok(memberRec(1L, 2L)), ResponseEntity.ok(memberRec(1L)));

        assertEquals(List.of(1L, 2L), manager.getGroupQqIdList(GROUP_ID));
        manager.advance(TimeUnit.MINUTES.toMillis(16));
        manager.removeCachedMember(GROUP_ID, 2L);
        assertEquals(List.of(1L), manager.getGroupQqIdList(GROUP_ID));
        verify(bot, times(2)).sendRequest(any(GroupMemberReqParam.class), eq(GroupMemberRec.class));
    }

    @Test
    @DisplayName("强制刷新群成员列表使用 no_cache=true 并同步刷新QQ缓存")
    void refreshGroupMemberList_shouldUseNoCacheTrueAndRefreshCache() {
        when(bot.sendRequest(any(GroupMemberReqParam.class), eq(GroupMemberRec.class)))
                .thenReturn(ResponseEntity.ok(memberRec(1L, 2L)), ResponseEntity.ok(memberRec(2L, 3L, 4L)));

        assertEquals(List.of(1L, 2L), manager.getGroupQqIdList(GROUP_ID));
        List<GroupMemberDataRec> refreshed = manager.refreshGroupMemberList(GROUP_ID);
        assertEquals(3, refreshed.size());
        assertEquals(List.of(2L, 3L, 4L), manager.getGroupQqIdList(GROUP_ID));

        ArgumentCaptor<BotHttpReqParam> captor = ArgumentCaptor.forClass(BotHttpReqParam.class);
        verify(bot, times(2)).sendRequest(captor.capture(), eq(GroupMemberRec.class));
        String refreshBody = JsonUtils.objToJson(captor.getAllValues().get(1).body());
        assertTrue(refreshBody.contains("\"no_cache\":true"));
    }

    /**
     * 构造群成员响应。
     *
     * @param qqIds 群成员QQ号
     * @return 群成员响应
     */
    private GroupMemberRec memberRec(long... qqIds) {
        GroupMemberRec rec = new GroupMemberRec();
        List<GroupMemberDataRec> dataList = Arrays.stream(qqIds).mapToObj(qqId -> {
            GroupMemberDataRec data = new GroupMemberDataRec();
            data.setUserId(qqId);
            return data;
        }).toList();
        rec.setData(dataList);
        return rec;
    }

    /**
     * 可控制时间源的TornQqUserManager测试子类。
     */
    private static class TestableTornQqUserManager extends TornQqUserManager {
        private long now;

        /**
         * 构造测试子类。
         *
         * @param bot        机器人客户端
         * @param initialNow 初始毫秒时间戳
         */
        TestableTornQqUserManager(Bot bot, long initialNow) {
            super(bot);
            this.now = initialNow;
        }

        /**
         * 推进测试时间。
         *
         * @param millis 推进的毫秒数
         */
        void advance(long millis) {
            this.now += millis;
        }

        @Override
        protected long currentTimeMillis() {
            return now;
        }
    }
}
