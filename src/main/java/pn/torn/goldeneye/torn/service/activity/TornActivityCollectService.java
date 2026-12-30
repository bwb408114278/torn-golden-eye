package pn.torn.goldeneye.torn.service.activity;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;
import pn.torn.goldeneye.base.torn.TornApi;
import pn.torn.goldeneye.configuration.DynamicTaskService;
import pn.torn.goldeneye.configuration.property.ProjectProperty;
import pn.torn.goldeneye.constants.InitOrderConstants;
import pn.torn.goldeneye.constants.bot.BotConstants;
import pn.torn.goldeneye.constants.torn.SettingConstants;
import pn.torn.goldeneye.repository.model.setting.TornSettingFactionDO;
import pn.torn.goldeneye.torn.manager.setting.SysSettingManager;
import pn.torn.goldeneye.torn.manager.setting.TornSettingFactionManager;
import pn.torn.goldeneye.torn.model.activity.TornFactionHofDTO;
import pn.torn.goldeneye.torn.model.activity.TornFactionHofVO;
import pn.torn.goldeneye.torn.model.faction.member.TornFactionMemberDTO;
import pn.torn.goldeneye.torn.model.faction.member.TornFactionMemberListVO;
import pn.torn.goldeneye.utils.DateTimeUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 活跃度数据采集服务
 * <p>
 * 每日 6:00 通过动态定时任务刷新黄金+帮派列表，与{@code torn_setting_faction}有效配置帮派
 * 按 ID 并集后发布采集名单；
 * 每 15 分钟轮询帮派成员 last_action 时间戳，由 {@link ActivityRedisWriter} 写入 Redis V3 Bitmap
 * （active/idle互斥三态）、帮派聚合快照与日终归档索引。不再写 V2 新数据，V2 Key 仅保留查询端兼容读取。
 * <p>
 * 采集按批提交并以最小批次间隔平滑控速：每批 20 个帮派、批间隔不小于 2 秒，峰值不超过
 * 10 req/s（600 req/min），低于普通优先级 800 req/min 的 IP 限流上限，避免多个批次在窗口内
 * 突发打满配额导致尾部请求等待滑出。
 * <p>
 * 采集在专用调度器 activityCollectScheduler 上串行执行：一批帮派的成员请求最坏可能持续到分钟级，
 * 不允许占用默认调度器线程，否则同窗口的其它定时任务只能排队等待。
 *
 * @author Bai
 * @version 1.10.1
 * @since 2026.07.07
 */
@Slf4j
@Service
@Order(InitOrderConstants.TORN_USER_DATA)
public class TornActivityCollectService {
    private final TornApi tornApi;
    private final ActivityRedisWriter activityRedisWriter;
    private final DynamicTaskService taskService;
    private final SysSettingManager settingManager;
    private final ProjectProperty projectProperty;
    private final TornSettingFactionManager settingFactionManager;
    @Qualifier("activityCollectExecutor")
    private final SimpleAsyncTaskExecutor executor;
    /**
     * 批次间等待策略，测试可替换为不阻塞的桩实现
     */
    private BatchPacer batchPacer = Thread::sleep;

    /**
     * 热力图产品时区（采集、归档与查询范围解析共用）
     */
    public static final ZoneId HEATMAP_ZONE = ZoneId.of("Asia/Shanghai");

    /**
     * 每批采集的帮派数量
     */
    static final int COLLECTION_BATCH_SIZE = 20;
    /**
     * 相邻批次的最小间隔（毫秒）：20个/2秒峰值不超过10 req/s
     */
    static final long BATCH_MIN_INTERVAL_MS = 2_000L;

    /**
     * 最近一次成功 HoF 刷新的 Gold+ 帮派 ID 来源；刷新失败时保留
     */
    private final AtomicReference<List<Long>> goldPlusFactionIds = new AtomicReference<>(List.of());
    /**
     * 发布的采集帮派并集名单（Gold+ ∪ 有效配置帮派），不可变
     */
    private final AtomicReference<List<Long>> trackedFactionIds = new AtomicReference<>(List.of());
    private final AtomicBoolean collecting = new AtomicBoolean(false);

    /**
     * 创建活跃度采集服务。
     *
     * @param tornApi               Torn API 客户端
     * @param activityRedisWriter   活跃度 Redis 写入组件
     * @param taskService           动态任务服务
     * @param settingManager        系统设置管理器
     * @param projectProperty       项目配置
     * @param settingFactionManager 帮派配置管理器（提供有效配置帮派来源）
     * @param executor              活跃度采集专用执行器
     */
    public TornActivityCollectService(TornApi tornApi,
                                      ActivityRedisWriter activityRedisWriter,
                                      DynamicTaskService taskService,
                                      SysSettingManager settingManager,
                                      ProjectProperty projectProperty,
                                      TornSettingFactionManager settingFactionManager,
                                      @Qualifier("activityCollectExecutor") SimpleAsyncTaskExecutor executor) {
        this.tornApi = tornApi;
        this.activityRedisWriter = activityRedisWriter;
        this.taskService = taskService;
        this.settingManager = settingManager;
        this.projectProperty = projectProperty;
        this.settingFactionManager = settingFactionManager;
        this.executor = executor;
    }

    /**
     * 替换批次限速等待策略，供测试注入不阻塞桩实现。
     *
     * @param batchPacer 批次间等待策略
     */
    void setBatchPacer(BatchPacer batchPacer) {
        this.batchPacer = batchPacer;
    }

    /**
     * 应用启动后初始化：检查上次刷新日期，决定是否立即补刷 + 注册次日定时任务。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void init() {
        if (!BotConstants.ENV_PROD.equals(projectProperty.getEnv())) {
            return;
        }

        // 先从 Redis 恢复上次刷新的来源与最终帮派列表，避免重启后数据丢失
        loadFactionListFromRedis();

        String lastRefreshStr = settingManager.getSettingValue(SettingConstants.KEY_ACTIVITY_FACTION_LOAD);
        LocalDate lastRefresh = DateTimeUtils.convertToDate(lastRefreshStr);
        boolean needRefresh = trackedFactionIds.get().isEmpty()
                || lastRefresh.isBefore(DateTimeUtils.nowDate());
        if (needRefresh) {
            refreshFactionList();
        } else {
            log.info("帮派列表已从 Redis 恢复, 帮派数={}, 今日已刷新跳过", trackedFactionIds.get().size());
        }

        scheduleNextRefresh();
    }

    /**
     * 每15分钟执行一次活跃度采集：在专用调度器上串行执行，与默认调度器上的其它定时任务互不阻塞。
     */
    @Scheduled(cron = "0 */15 * * * *", scheduler = "activityCollectScheduler")
    public void collectActivity() {
        if (!BotConstants.ENV_PROD.equals(projectProperty.getEnv())) {
            return;
        }

        if (!collecting.compareAndSet(false, true)) {
            log.warn("上一轮活跃度采集尚未完成，跳过本次调度");
            return;
        }

        long startTime = System.currentTimeMillis();
        List<Long> factions = new ArrayList<>(trackedFactionIds.get());
        int successCount = 0;
        int failureCount = 0;
        try {
            if (factions.isEmpty()) {
                log.warn("帮派列表为空，跳过本次采集");
                return;
            }

            log.info("开始活跃度采集, 帮派数={}", factions.size());
            boolean aborted = false;
            for (int i = 0; i < factions.size() && !aborted; i += COLLECTION_BATCH_SIZE) {
                long batchStartTime = System.currentTimeMillis();
                List<Long> batch = factions.subList(i, Math.min(i + COLLECTION_BATCH_SIZE, factions.size()));
                BatchResult result = processBatch(batch);
                successCount += result.successCount();
                failureCount += result.failureCount();
                if (i + COLLECTION_BATCH_SIZE < factions.size()) {
                    long elapsed = System.currentTimeMillis() - batchStartTime;
                    if (elapsed < BATCH_MIN_INTERVAL_MS) {
                        aborted = !waitBetweenBatches(BATCH_MIN_INTERVAL_MS - elapsed);
                    }
                }
            }
        } finally {
            collecting.set(false);
            log.info("活跃度采集完成, 帮派数={}, 成功={}, 失败={}, 耗时={}ms",
                    factions.size(), successCount, failureCount, System.currentTimeMillis() - startTime);
        }
    }

    /**
     * 刷新帮派采集名单：更新 Gold+ 来源、合并有效配置帮派并集、刷新名称缓存。
     * <p>
     * HoF 刷新失败或空响应时保留上次成功 Gold+ 来源，仍实时读取配置来源合并，
     * 已配置低段位帮派不因 HoF 失败停止采集。
     */
    public void refreshFactionList() {
        log.info("开始刷新帮派列表...");

        List<TornFactionHofVO.FactionHofEntry> entries;
        try {
            entries = fetchGoldPlusEntries();
        } catch (Exception e) {
            log.warn("帮派列表刷新失败，保持现有 Gold+ 来源", e);
            entries = List.of();
        }
        List<TornFactionHofVO.FactionHofEntry> hofNameEntries;
        if (entries.isEmpty()) {
            log.warn("帮派列表刷新失败，保持现有 Gold+ 来源");
            hofNameEntries = List.of();
        } else {
            List<Long> refreshedGoldPlusIds = entries.stream()
                    .map(TornFactionHofVO.FactionHofEntry::getId)
                    .distinct()
                    .sorted()
                    .toList();
            goldPlusFactionIds.set(refreshedGoldPlusIds);
            hofNameEntries = entries;
            activityRedisWriter.persistGoldPlusFactionIds(refreshedGoldPlusIds);
        }

        List<TornSettingFactionDO> settingFactions = settingFactionManager.getList();
        List<Long> merged = mergeTrackedFactionIds(goldPlusFactionIds.get(), settingFactions);
        trackedFactionIds.set(merged);

        // 持久化帮派列表到 Redis，重启后可恢复（Redis 异常不影响核心流程）
        try {
            activityRedisWriter.persistFactionListToRedis(merged);
            activityRedisWriter.persistFactionNamesToRedis(hofNameEntries, settingFactions);
        } catch (Exception e) {
            log.warn("帮派列表持久化到 Redis 失败: {}", e.getMessage());
        }

        settingManager.updateSetting(SettingConstants.KEY_ACTIVITY_FACTION_LOAD,
                DateTimeUtils.convertToString(DateTimeUtils.nowDate()));
        log.info("帮派列表刷新完成, 帮派数={}", trackedFactionIds.get().size());
        scheduleNextRefresh();
    }

    /**
     * 通过线程池并行处理一批帮派的活跃度采集
     *
     * @param batch 帮派 ID 批次
     * @return 本批采集成功与失败数量
     */
    BatchResult processBatch(List<Long> batch) {
        List<CompletableFuture<Boolean>> futures = new ArrayList<>(batch.size());
        for (Long factionId : batch) {
            try {
                futures.add(CompletableFuture.supplyAsync(() -> collectFaction(factionId), executor));
            } catch (RejectedExecutionException e) {
                log.warn("活跃度采集任务提交被拒绝, 已提交={}, 未提交={}",
                        futures.size(), batch.size() - futures.size(), e);
                break;
            }
        }
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
        int successCount = (int) futures.stream().filter(CompletableFuture::join).count();
        return new BatchResult(successCount, batch.size() - successCount);
    }

    /**
     * 从 Redis 加载已持久化的帮派列表到内存。
     */
    private void loadFactionListFromRedis() {
        ActivityRedisWriter.TrackedFactionSnapshot snapshot = activityRedisWriter.loadTrackedFactions();
        if (!snapshot.goldPlusFactionIds().isEmpty()) {
            goldPlusFactionIds.set(snapshot.goldPlusFactionIds());
        }
        if (!snapshot.trackedFactionIds().isEmpty()) {
            trackedFactionIds.set(new ArrayList<>(snapshot.trackedFactionIds()));
            log.info("从 Redis 加载帮派列表, 帮派数={}", snapshot.trackedFactionIds().size());
        }
    }

    /**
     * 按帮派 ID 去重并排序，合并 Gold+ 来源与有效配置帮派来源。
     *
     * @param goldPlusIds     最近一次成功 HoF 刷新的 Gold+ 帮派 ID 集合
     * @param settingFactions 当前有效配置帮派列表
     * @return 去重升序的不可变采集名单
     */
    static List<Long> mergeTrackedFactionIds(List<Long> goldPlusIds, List<TornSettingFactionDO> settingFactions) {
        TreeSet<Long> mergedIds = new TreeSet<>(goldPlusIds);
        if (!CollectionUtils.isEmpty(settingFactions)) {
            settingFactions.stream()
                    .map(TornSettingFactionDO::getId)
                    .filter(Objects::nonNull)
                    .forEach(mergedIds::add);
        }
        return List.copyOf(mergedIds);
    }

    /**
     * 注册次日 6:00 的刷新任务。
     */
    private void scheduleNextRefresh() {
        LocalDateTime nextTime = DateTimeUtils.nowDate().plusDays(1).atTime(6, 0, 0);
        taskService.updateTask("activity-faction-refresh", this::refreshFactionList, nextTime);
    }

    /**
     * 从 Torn API 分页获取所有黄金及以上等级的帮派条目。
     *
     * @return 黄金+帮派条目列表（含 ID 和名称）
     */
    private List<TornFactionHofVO.FactionHofEntry> fetchGoldPlusEntries() {
        List<TornFactionHofVO.FactionHofEntry> result = new ArrayList<>();
        int offset = 0;
        boolean hasMore = true;

        while (hasMore) {
            TornFactionHofDTO dto = new TornFactionHofDTO("rank", 100, offset);
            TornFactionHofVO resp = tornApi.sendRequest(dto, TornFactionHofVO.class);
            if (resp == null || CollectionUtils.isEmpty(resp.getFactionHof())) {
                break;
            }
            hasMore = collectGoldPlusEntries(resp, result);
            offset += 100;
        }
        return result;
    }

    /**
     * 从 factionhof 响应中收集黄金+帮派条目，遇到非黄金帮派时返回 false 停止翻页。
     *
     * @param resp   factionhof API 响应
     * @param result 收集结果的目标列表
     * @return true 表示可以继续翻页，false 表示已到达黄金等级边界
     */
    private boolean collectGoldPlusEntries(TornFactionHofVO resp, List<TornFactionHofVO.FactionHofEntry> result) {
        for (TornFactionHofVO.FactionHofEntry e : resp.getFactionHof()) {
            if (!isGoldPlusRank(e.getRank())) {
                return false;
            }
            result.add(e);
        }
        return true;
    }

    /**
     * 判断帮派等级是否为黄金及以上。
     *
     * @param rank 帮派等级字符串
     * @return true 表示黄金/白金/钻石等级
     */
    private static boolean isGoldPlusRank(String rank) {
        return rank != null && (rank.startsWith("Diamond")
                || rank.startsWith("Platinum")
                || rank.startsWith("Gold"));
    }

    /**
     * 采集单个帮派成员的活跃度并交由 Redis 写入组件持久化。
     *
     * @param factionId 帮派 ID
     * @return true 表示采集并写入成功
     */
    private boolean collectFaction(long factionId) {
        TornFactionMemberListVO resp;
        try {
            resp = tornApi.sendRequest(new TornFactionMemberDTO(factionId), TornFactionMemberListVO.class);
        } catch (Exception e) {
            log.warn("采集帮派 {} 失败", factionId, e);
            return false;
        }
        if (resp == null || resp.getMembers() == null) {
            return false;
        }
        return activityRedisWriter.writeActivity(factionId, resp, DateTimeUtils.nowDateTime());
    }

    /**
     * 批次间等待补足最小间隔，被中断时恢复中断标记并返回 false。
     *
     * @param millis 等待毫秒数
     * @return true 表示等待正常完成，false 表示等待被中断
     */
    private boolean waitBetweenBatches(long millis) {
        try {
            batchPacer.sleep(millis);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * 批次间限速等待策略，测试可注入不阻塞的桩实现。
     */
    @FunctionalInterface
    interface BatchPacer {
        /**
         * 等待指定时长。
         *
         * @param millis 等待毫秒数
         * @throws InterruptedException 等待被中断时抛出
         */
        void sleep(long millis) throws InterruptedException;
    }

    /**
     * 单批采集结果统计。
     *
     * @param successCount 成功采集的帮派数
     * @param failureCount 失败采集的帮派数
     */
    record BatchResult(
            int successCount,
            int failureCount) {
    }
}
