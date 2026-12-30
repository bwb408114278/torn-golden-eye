package pn.torn.goldeneye.torn.service.activity;

import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import pn.torn.goldeneye.repository.model.setting.TornSettingFactionDO;
import pn.torn.goldeneye.torn.model.activity.ActivityEvidence;
import pn.torn.goldeneye.torn.model.activity.TornFactionHofVO;
import pn.torn.goldeneye.torn.model.faction.member.TornFactionMemberListVO;
import pn.torn.goldeneye.torn.model.faction.member.TornFactionMemberVO;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.BiFunction;

/**
 * 活跃度数据 Redis 写入组件
 * <p>
 * 承接活跃度采集的 Redis 持久化职责：单帮派采集结果通过一个 Pipeline 批量写入
 * V3 三态 Bitmap、帮派聚合快照、日终归档索引、名称缓存与成员快照，
 * 同时负责采集名单与 Gold+ 来源的 Redis 恢复和持久化。
 *
 * @author Bai
 * @version 1.10.1
 * @since 2026.12.29
 */
@Slf4j
@Component
public class ActivityRedisWriter {
    private static final String REDIS_MEMBERS_PREFIX = "faction:members:";
    private static final int BITMAP_TTL_DAYS = 30;
    private static final int MEMBERS_TTL_DAYS = 7;
    private static final String REDIS_TRACKED_FACTIONS_KEY = "faction:tracked";
    private static final int TRACKED_FACTIONS_TTL_DAYS = 7;
    private static final int ARCHIVE_DATES_TTL_DAYS = 30;

    private final StringRedisTemplate redisTemplate;

    /**
     * 创建活跃度 Redis 写入组件。
     *
     * @param redisTemplate Redis 操作模板
     */
    public ActivityRedisWriter(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * 从 Redis 恢复最后一次成功 HoF 的 Gold+ 来源与发布的采集名单。
     *
     * @return 恢复的帮派名单快照
     */
    TrackedFactionSnapshot loadTrackedFactions() {
        Set<String> goldPlusMembers = redisTemplate.opsForSet().members(ActivityRedisKeys.v3TrackedGoldPlus());
        List<Long> goldPlusIds = goldPlusMembers == null || goldPlusMembers.isEmpty()
                ? List.of()
                : goldPlusMembers.stream().map(Long::parseLong).sorted().toList();
        Set<String> members = redisTemplate.opsForSet().members(REDIS_TRACKED_FACTIONS_KEY);
        List<Long> trackedIds = members == null || members.isEmpty()
                ? List.of()
                : members.stream().map(Long::parseLong).toList();
        return new TrackedFactionSnapshot(goldPlusIds, trackedIds);
    }

    /**
     * 将帮派ID列表持久化到 Redis Set，供重启恢复。
     *
     * @param factions 帮派ID列表
     */
    void persistFactionListToRedis(List<Long> factions) {
        String[] ids = factions.stream().map(String::valueOf).toArray(String[]::new);
        redisTemplate.delete(REDIS_TRACKED_FACTIONS_KEY);
        redisTemplate.opsForSet().add(REDIS_TRACKED_FACTIONS_KEY, ids);
        redisTemplate.expire(REDIS_TRACKED_FACTIONS_KEY, Duration.ofDays(TRACKED_FACTIONS_TTL_DAYS));
        log.debug("帮派列表已持久化到 Redis, 帮派数={}", factions.size());
    }

    /**
     * 原子替换最后一次成功 HoF 的 Gold+ 来源。
     *
     * @param factions Gold+ 帮派 ID 列表
     */
    void persistGoldPlusFactionIds(List<Long> factions) {
        String temporaryKey = ActivityRedisKeys.v3TrackedGoldPlus() + ":tmp:" + UUID.randomUUID();
        try {
            String[] ids = factions.stream().map(String::valueOf).toArray(String[]::new);
            redisTemplate.delete(temporaryKey);
            redisTemplate.opsForSet().add(temporaryKey, ids);
            redisTemplate.expire(temporaryKey, Duration.ofDays(TRACKED_FACTIONS_TTL_DAYS));
            redisTemplate.rename(temporaryKey, ActivityRedisKeys.v3TrackedGoldPlus());
            redisTemplate.expire(ActivityRedisKeys.v3TrackedGoldPlus(), Duration.ofDays(TRACKED_FACTIONS_TTL_DAYS));
        } catch (Exception e) {
            try {
                redisTemplate.delete(temporaryKey);
            } catch (Exception cleanupException) {
                log.warn("清理 Gold+ 来源临时集合失败", cleanupException);
            }
            log.warn("Gold+ 来源持久化到 Redis 失败: {}", e.getMessage());
        }
    }

    /**
     * 将帮派名称批量写入名称缓存 Hash：先写 HoF 名称，再以配置表名称补充；
     * 配置表由运维维护视为更可靠来源，与 HoF 重叠时覆盖。
     *
     * @param hofEntries      本轮 HoF 黄金+帮派条目列表（失败时为空列表）
     * @param settingFactions 当前有效配置帮派列表
     */
    void persistFactionNamesToRedis(List<TornFactionHofVO.FactionHofEntry> hofEntries,
                                    List<TornSettingFactionDO> settingFactions) {
        Map<String, String> nameMap = HashMap.newHashMap(hofEntries.size() + settingFactions.size());
        for (TornFactionHofVO.FactionHofEntry e : hofEntries) {
            if (e.getName() != null && !e.getName().isBlank()) {
                nameMap.put(ActivityRedisKeys.factionNameField(e.getId()), e.getName());
            }
        }
        for (TornSettingFactionDO setting : settingFactions) {
            if (setting.getFactionName() != null && !setting.getFactionName().isBlank()) {
                nameMap.put(ActivityRedisKeys.factionNameField(setting.getId()), setting.getFactionName());
            }
        }
        if (!nameMap.isEmpty()) {
            redisTemplate.opsForHash().putAll(ActivityRedisKeys.FACTION_NAME_CACHE_KEY, nameMap);
        }
    }

    /**
     * 将单个帮派成员的活跃度写入 Redis：V3 三态 Bitmap、帮派聚合快照和日终归档索引，
     * 并同步更新成员列表缓存与名称缓存。
     * <p>
     * 所有 Redis 写操作通过单个 Pipeline 批量提交，将 N 次网络往返压缩为 1 次；
     * Redis 写入失败时清理临时成员集合，不留下半成品。
     *
     * @param factionId      帮派 ID
     * @param resp           帮派成员列表响应
     * @param collectionTime 本轮统一采集时刻
     * @return true 表示写入成功，false 表示写入失败且临时 key 已清理
     */
    boolean writeActivity(long factionId, TornFactionMemberListVO resp, LocalDateTime collectionTime) {
        String membersKey = REDIS_MEMBERS_PREFIX + factionId;
        String temporaryMembersKey = membersKey + ":tmp:" + UUID.randomUUID();
        try {
            LocalDate today = collectionTime.toLocalDate();
            int slot = calculateSlotIndex(collectionTime);
            Duration bitmapTtl = Duration.ofDays(BITMAP_TTL_DAYS);
            Duration membersTtl = Duration.ofDays(MEMBERS_TTL_DAYS);
            long collectedAtEpochSecond = collectionTime
                    .atZone(TornActivityCollectService.HEATMAP_ZONE).toEpochSecond();
            CollectionMetadata metadata = new CollectionMetadata(
                    collectedAtEpochSecond, today, slot, bitmapTtl, membersTtl,
                    temporaryMembersKey, membersKey);
            CollectionContext ctx = prepareCollectionContext(resp, metadata);
            executeRedisPipeline(factionId, ctx);
            return true;
        } catch (Exception e) {
            cleanupTemporaryMembersKey(temporaryMembersKey, factionId);
            log.warn("采集帮派 {} 失败", factionId, e);
            return false;
        }
    }

    /**
     * 清理帮派临时成员集合 key。
     *
     * @param temporaryMembersKey 临时成员集合 key
     * @param factionId           帮派 ID（日志定位用）
     */
    private void cleanupTemporaryMembersKey(String temporaryMembersKey, long factionId) {
        try {
            redisTemplate.delete(temporaryMembersKey);
        } catch (Exception cleanupException) {
            log.warn("清理帮派 {} 临时成员集合失败", factionId, cleanupException);
        }
    }

    /**
     * 采集预计算上下文，避免在 Pipeline lambda 中重复流操作。
     *
     * @param allMemberIds        全部有效成员 ID
     * @param activeUserIds       有效活跃（Online 或 15 分钟内动作）的成员 ID
     * @param idleOnlyUserIds     idle-only（Idle 且无近期动作）的成员 ID
     * @param userNameMap         用户名称映射
     * @param today               今天日期
     * @param slot                当前槽位
     * @param bitmapTtl           Bitmap TTL
     * @param membersTtl          成员集合 TTL
     * @param temporaryMembersKey 临时成员集合 key
     * @param membersKey          成员集合 key
     */
    private record CollectionContext(
            List<Long> allMemberIds,
            List<Long> activeUserIds,
            List<Long> idleOnlyUserIds,
            Map<String, String> userNameMap,
            LocalDate today,
            int slot,
            Duration bitmapTtl,
            Duration membersTtl,
            String temporaryMembersKey,
            String membersKey) {
    }

    /**
     * 单次帮派采集的不可变元数据，确保时间、槽位、TTL 和成员快照 key 使用同一上下文。
     *
     * @param collectedAtEpochSecond 本轮统一采集时刻的 epoch 秒
     * @param today                  当前采集日期
     * @param slot                   当前 15 分钟槽位
     * @param bitmapTtl              活跃度数据 TTL
     * @param membersTtl             成员快照 TTL
     * @param temporaryMembersKey    临时成员快照 key
     * @param membersKey             正式成员快照 key
     */
    private record CollectionMetadata(
            long collectedAtEpochSecond,
            LocalDate today,
            int slot,
            Duration bitmapTtl,
            Duration membersTtl,
            String temporaryMembersKey,
            String membersKey) {
    }

    /**
     * 预计算采集判定结果和成员 ID 列表。
     *
     * @param resp     帮派成员列表响应
     * @param metadata 单次采集元数据
     * @return 采集上下文
     */
    private CollectionContext prepareCollectionContext(
            TornFactionMemberListVO resp, CollectionMetadata metadata) {
        List<Long> allMemberIds = new ArrayList<>();
        List<Long> activeUserIds = new ArrayList<>();
        List<Long> idleOnlyUserIds = new ArrayList<>();
        Map<String, String> userNameMap = HashMap.newHashMap(resp.getMembers().size());

        for (TornFactionMemberVO m : resp.getMembers()) {
            if (m.getId() == null) {
                continue;
            }
            long userId = m.getId();
            allMemberIds.add(userId);

            if (m.getName() != null && !m.getName().isBlank()) {
                userNameMap.put(ActivityRedisKeys.userNameField(userId), m.getName());
            }

            ActivityEvidence evidence = ActivityEvidenceClassifier.classifyActivity(
                    m.getLastAction(), metadata.collectedAtEpochSecond());
            if (evidence.effectiveActive()) {
                activeUserIds.add(userId);
            }
            if (evidence.idleOnly()) {
                idleOnlyUserIds.add(userId);
            }
        }

        return new CollectionContext(allMemberIds, activeUserIds, idleOnlyUserIds,
                userNameMap, metadata.today(), metadata.slot(),
                metadata.bitmapTtl(), metadata.membersTtl(), metadata.temporaryMembersKey(),
                metadata.membersKey());
    }

    /**
     * 单个 Pipeline 批量提交所有 V3 Redis 写命令。
     *
     * @param factionId 帮派 ID
     * @param ctx       采集上下文（含日期、槽位、TTL、key 等全部信息）
     */
    private void executeRedisPipeline(long factionId, CollectionContext ctx) {
        FactionSlotCounts slotCounts = new FactionSlotCounts(
                encodeSlotValue(ctx.activeUserIds().size()),
                encodeSlotValue(ctx.idleOnlyUserIds().size()),
                encodeSlotValue(ctx.allMemberIds().size()));
        String[] memberIdArray = ctx.allMemberIds().stream().map(String::valueOf).toArray(String[]::new);

        redisTemplate.executePipelined((RedisCallback<Object>) conn -> {
            // 1. V3 个人维度：每个有效成员写 observed Bitmap
            for (Long userId : ctx.allMemberIds()) {
                byte[] key = ActivityRedisKeys.v3UserObserved(userId, ctx.today())
                        .getBytes(StandardCharsets.UTF_8);
                conn.stringCommands().setBit(key, ctx.slot(), true);
                conn.keyCommands().expire(key, ctx.bitmapTtl().toSeconds());
            }

            // 2. V3 个人维度：有效活跃 Bitmap（显式布尔状态支持同槽重采清除旧 true 位）
            writeBitmapSlot(conn, ctx.allMemberIds(), ctx.activeUserIds(),
                    ctx.today(), ctx.slot(), ctx.bitmapTtl(),
                    ActivityRedisKeys::v3UserActive);

            // 3. V3 个人维度：idle-only Bitmap
            writeBitmapSlot(conn, ctx.allMemberIds(), ctx.idleOnlyUserIds(),
                    ctx.today(), ctx.slot(), ctx.bitmapTtl(),
                    ActivityRedisKeys::v3UserIdle);

            // 4. V3 帮派维度：active/idle/member 槽值与 observed Bitmap
            writeFactionSlot(conn, factionId, ctx.today(), ctx.slot(), ctx.bitmapTtl(), slotCounts);

            // 5. V3 日终归档索引：当日 observed 用户集与成功采集帮派集
            writeArchiveIndex(conn, factionId, ctx);

            // 6. 名称缓存：用户名
            writeUserNameCache(conn, ctx.userNameMap());

            // 7. 通过临时集合原子替换成员快照，避免查询端观察到空集合
            replaceMemberSnapshot(conn, memberIdArray, ctx.temporaryMembersKey(),
                    ctx.membersKey(), ctx.membersTtl());
            return null;
        });
    }

    /**
     * 批量写入用户活跃 Bitmap 单槽位。
     *
     * @param conn            Redis 连接
     * @param allMemberIds    全部有效成员 ID
     * @param evidenceUserIds 当前证据成立的用户 ID
     * @param today           今天日期
     * @param slot            槽位
     * @param bitmapTtl       Bitmap TTL
     * @param keyBuilder      key 构造函数
     */
    private void writeBitmapSlot(RedisConnection conn,
                                 List<Long> allMemberIds, List<Long> evidenceUserIds,
                                 LocalDate today, int slot, Duration bitmapTtl,
                                 BiFunction<Long, LocalDate, String> keyBuilder) {
        for (Map.Entry<Long, Boolean> state : buildEvidenceStates(allMemberIds, evidenceUserIds).entrySet()) {
            Long userId = state.getKey();
            byte[] key = keyBuilder.apply(userId, today).getBytes(StandardCharsets.UTF_8);
            conn.stringCommands().setBit(key, slot, state.getValue());
            conn.keyCommands().expire(key, bitmapTtl.toSeconds());
        }
    }

    /**
     * 帮派维度单槽三类计数值（各为长度 1 的无符号字节数组）。
     *
     * @param activeCount 有效活跃人数槽值
     * @param idleCount   idle-only 人数槽值
     * @param memberCount 有效成员数槽值
     */
    private record FactionSlotCounts(
            byte[] activeCount,
            byte[] idleCount,
            byte[] memberCount) {

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof FactionSlotCounts(var thatActiveCount, var thatIdleCount, var thatMemberCount))) {
                return false;
            }
            return Arrays.equals(activeCount, thatActiveCount)
                    && Arrays.equals(idleCount, thatIdleCount)
                    && Arrays.equals(memberCount, thatMemberCount);
        }

        @Override
        public int hashCode() {
            int result = Arrays.hashCode(activeCount);
            result = 31 * result + Arrays.hashCode(idleCount);
            result = 31 * result + Arrays.hashCode(memberCount);
            return result;
        }

        @Override
        public String toString() {
            return "FactionSlotCounts[activeCount=" + Arrays.toString(activeCount)
                    + ", idleCount=" + Arrays.toString(idleCount)
                    + ", memberCount=" + Arrays.toString(memberCount) + "]";
        }
    }

    /**
     * 写入 V3 帮派维度槽数据。
     *
     * @param conn       Redis 连接
     * @param factionId  帮派 ID
     * @param today      今天日期
     * @param slot       槽位
     * @param bitmapTtl  Bitmap TTL
     * @param slotCounts 帮派单槽三类计数值
     */
    private void writeFactionSlot(RedisConnection conn,
                                  long factionId, LocalDate today, int slot, Duration bitmapTtl,
                                  FactionSlotCounts slotCounts) {
        byte[] activeCountKey = ActivityRedisKeys.v3FactionActiveCount(factionId, today)
                .getBytes(StandardCharsets.UTF_8);
        conn.stringCommands().setRange(activeCountKey, slotCounts.activeCount(), slot);
        conn.keyCommands().expire(activeCountKey, bitmapTtl.toSeconds());

        byte[] idleCountKey = ActivityRedisKeys.v3FactionIdleCount(factionId, today)
                .getBytes(StandardCharsets.UTF_8);
        conn.stringCommands().setRange(idleCountKey, slotCounts.idleCount(), slot);
        conn.keyCommands().expire(idleCountKey, bitmapTtl.toSeconds());

        byte[] memberCountKey = ActivityRedisKeys.v3FactionMemberCount(factionId, today)
                .getBytes(StandardCharsets.UTF_8);
        conn.stringCommands().setRange(memberCountKey, slotCounts.memberCount(), slot);
        conn.keyCommands().expire(memberCountKey, bitmapTtl.toSeconds());

        byte[] observedKey = ActivityRedisKeys.v3FactionObserved(factionId, today)
                .getBytes(StandardCharsets.UTF_8);
        conn.stringCommands().setBit(observedKey, slot, true);
        conn.keyCommands().expire(observedKey, bitmapTtl.toSeconds());
    }

    /**
     * 写入 V3 日终归档索引：当日 observed 用户 Set 与成功采集帮派 Set。
     *
     * @param conn      Redis 连接
     * @param factionId 本轮成功采集的帮派 ID
     * @param ctx       采集上下文
     */
    private void writeArchiveIndex(RedisConnection conn, long factionId, CollectionContext ctx) {
        byte[] archiveUsersKey = ActivityRedisKeys.v3ArchiveUsers(ctx.today())
                .getBytes(StandardCharsets.UTF_8);
        byte[][] userIdMembers = ctx.allMemberIds().stream()
                .map(id -> String.valueOf(id).getBytes(StandardCharsets.UTF_8))
                .toArray(byte[][]::new);
        conn.setCommands().sAdd(archiveUsersKey, userIdMembers);
        conn.keyCommands().expire(archiveUsersKey, ctx.bitmapTtl().toSeconds());

        byte[] archiveFactionsKey = ActivityRedisKeys.v3ArchiveFactions(ctx.today())
                .getBytes(StandardCharsets.UTF_8);
        conn.setCommands().sAdd(archiveFactionsKey,
                String.valueOf(factionId).getBytes(StandardCharsets.UTF_8));
        conn.keyCommands().expire(archiveFactionsKey, ctx.bitmapTtl().toSeconds());

        byte[] archiveDatesKey = ActivityRedisKeys.v3ArchiveDates().getBytes(StandardCharsets.UTF_8);
        byte[] dateMember = ctx.today().toString().getBytes(StandardCharsets.UTF_8);
        conn.zSetCommands().zAdd(archiveDatesKey, ctx.today().toEpochDay(), dateMember);
        conn.keyCommands().expire(archiveDatesKey, Duration.ofDays(ARCHIVE_DATES_TTL_DAYS).toSeconds());
    }

    /**
     * 写入用户名称缓存 Hash。
     *
     * @param conn        Redis 连接
     * @param userNameMap 用户名映射
     */
    private void writeUserNameCache(RedisConnection conn, Map<String, String> userNameMap) {
        if (userNameMap.isEmpty()) {
            return;
        }
        byte[] userNameCacheRedisKeyBytes = ActivityRedisKeys.USER_NAME_CACHE_KEY
                .getBytes(StandardCharsets.UTF_8);
        for (Map.Entry<String, String> entry : userNameMap.entrySet()) {
            conn.hashCommands().hSet(userNameCacheRedisKeyBytes,
                    entry.getKey().getBytes(StandardCharsets.UTF_8),
                    entry.getValue().getBytes(StandardCharsets.UTF_8));
        }
    }

    /**
     * 通过临时集合原子替换成员快照。
     *
     * @param conn                Redis 连接
     * @param memberIdArray       成员 ID 数组
     * @param temporaryMembersKey 临时成员集合 key
     * @param membersKey          成员集合 key
     * @param membersTtl          成员集合 TTL
     */
    private void replaceMemberSnapshot(RedisConnection conn,
                                       String[] memberIdArray, String temporaryMembersKey,
                                       String membersKey, Duration membersTtl) {
        if (memberIdArray.length == 0) {
            conn.keyCommands().del(membersKey.getBytes(StandardCharsets.UTF_8));
            return;
        }
        byte[] tmpKey = temporaryMembersKey.getBytes(StandardCharsets.UTF_8);
        conn.setCommands().sAdd(tmpKey,
                Arrays.stream(memberIdArray).map(s -> s.getBytes(StandardCharsets.UTF_8))
                        .toArray(byte[][]::new));
        conn.keyCommands().expire(tmpKey, membersTtl.toSeconds());
        conn.keyCommands().rename(tmpKey, membersKey.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 将帮派单槽计数编码为一个无符号字节。
     *
     * @param slotValue 当前槽的计数值
     * @return 长度为 1 的字节数组
     */
    static byte[] encodeSlotValue(int slotValue) {
        if (slotValue < 0 || slotValue > 255) {
            throw new IllegalArgumentException("帮派槽位值超出 1 字节范围: " + slotValue);
        }
        return new byte[]{(byte) slotValue};
    }

    /**
     * 为全部成员生成当前证据槽的显式布尔状态，支持同槽重采时清除旧的 true 位。
     *
     * @param allMemberIds    全部有效成员 ID
     * @param evidenceUserIds 当前证据成立的成员 ID
     * @return 用户 ID 到当前槽状态的映射
     */
    static Map<Long, Boolean> buildEvidenceStates(List<Long> allMemberIds, List<Long> evidenceUserIds) {
        Set<Long> evidenceUserIdSet = new HashSet<>(evidenceUserIds);
        Map<Long, Boolean> states = HashMap.newHashMap(allMemberIds.size());
        for (Long userId : allMemberIds) {
            states.put(userId, evidenceUserIdSet.contains(userId));
        }
        return states;
    }

    /**
     * 计算当前时间对应的 Bitmap 槽位索引（每天 96 个槽，每 15 分钟一个）。
     *
     * @param collectionTime 采集时刻
     * @return 槽位索引 (0-95)
     */
    static int calculateSlotIndex(LocalDateTime collectionTime) {
        return collectionTime.getHour() * 4 + collectionTime.getMinute() / 15;
    }

    /**
     * Redis 中恢复的帮派名单快照。
     *
     * @param goldPlusFactionIds 最后一次成功 HoF 的 Gold+ 帮派 ID 列表
     * @param trackedFactionIds  最近发布的采集帮派并集名单
     */
    record TrackedFactionSnapshot(
            List<Long> goldPlusFactionIds,
            List<Long> trackedFactionIds) {
    }
}
