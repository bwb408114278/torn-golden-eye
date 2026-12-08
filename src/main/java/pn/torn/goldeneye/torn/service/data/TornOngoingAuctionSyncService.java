package pn.torn.goldeneye.torn.service.data;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;
import pn.torn.goldeneye.base.exception.BizException;
import pn.torn.goldeneye.base.torn.TornApi;
import pn.torn.goldeneye.configuration.DynamicTaskService;
import pn.torn.goldeneye.configuration.property.ProjectProperty;
import pn.torn.goldeneye.constants.InitOrderConstants;
import pn.torn.goldeneye.constants.bot.BotConstants;
import pn.torn.goldeneye.constants.torn.TornConstants;
import pn.torn.goldeneye.repository.dao.torn.TornAuctionOngoingDAO;
import pn.torn.goldeneye.repository.model.torn.TornAuctionOngoingDO;
import pn.torn.goldeneye.torn.manager.torn.TornItemsManager;
import pn.torn.goldeneye.torn.model.torn.auction.TornAuctionListVO;
import pn.torn.goldeneye.torn.model.torn.auction.TornAuctionVO;
import pn.torn.goldeneye.torn.model.torn.auction.TornOngoingAuctionDTO;
import pn.torn.goldeneye.torn.model.torn.auction.TornOngoingAuctionSyncSummary;
import pn.torn.goldeneye.utils.DateTimeUtils;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Torn当前在拍拍卖行定时同步服务
 *
 * <p>生产环境每小时自动拉取 Torn API v2 {@code /market/auctionhouse?cat=ongoing}，
 * 事务外完成翻页聚合与游戏内页码计算，再委托 {@link TornOngoingAuctionPersistenceService}
 * 在独立事务内做数据库增量 Diff；支持管理员手动立即触发同步。</p>
 *
 * @author Bai
 * @version 1.9.9
 * @since 2026.12.08
 */
@Service
@RequiredArgsConstructor
@Order(InitOrderConstants.TORN_AUCTION_ONGOING)
@Slf4j
public class TornOngoingAuctionSyncService {
    /**
     * 动态定时任务ID
     */
    public static final String TASK_ID = "auction-ongoing-reload";
    /**
     * 自动同步周期（小时）
     */
    private static final long SYNC_INTERVAL_HOURS = 1L;
    /**
     * 单轮最大翻页数，防止接口元数据异常导致死循环
     */
    private static final int MAX_PAGES = 20;
    /**
     * 游戏内拍卖行每页展示条数
     */
    private static final int GAME_PAGE_SIZE = 10;
    /**
     * 翻页请求间隔（毫秒）
     */
    private static final long PAGE_INTERVAL_MS = 1000L;

    private final DynamicTaskService taskService;
    private final ThreadPoolTaskExecutor virtualThreadExecutor;
    private final TornApi tornApi;
    private final TornItemsManager itemsManager;
    private final TornAuctionOngoingDAO ongoingDao;
    private final TornOngoingAuctionPersistenceService persistenceService;
    private final ProjectProperty projectProperty;

    private final AtomicBoolean syncing = new AtomicBoolean(false);

    /**
     * 生产环境启动时检测在拍表新鲜度并注册每小时滚动同步任务。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void init() {
        if (!BotConstants.ENV_PROD.equals(projectProperty.getEnv())) {
            return;
        }
        LocalDateTime latestSnapshot = ongoingDao.queryLatestSnapshotTime();
        LocalDateTime now = LocalDateTime.now();
        if (latestSnapshot == null || latestSnapshot.isBefore(now.minusHours(SYNC_INTERVAL_HOURS))) {
            CompletableFuture.runAsync(this::runScheduledSync, virtualThreadExecutor);
            return;
        }
        scheduleNext(latestSnapshot.plusHours(SYNC_INTERVAL_HOURS));
    }

    /**
     * 同步一次当前在拍拍卖行数据（支持手动触发与定时触发复用）。
     *
     * @param refreshSchedule 同步完成后是否顺延下一小时定时任务
     * @return 同步结果摘要
     */
    public TornOngoingAuctionSyncSummary syncOngoingAuctions(boolean refreshSchedule) {
        if (!syncing.compareAndSet(false, true)) {
            throw new BizException("当前拍卖正在同步中，请稍后再试");
        }
        try {
            FetchSnapshot snapshot = fetchAllOngoingPages();
            assignGamePageNumbers(snapshot.items());
            TornOngoingAuctionSyncSummary summary = persistenceService.applyIncrementalSync(
                    snapshot.items(), snapshot.snapshotTime());
            log.info("当前拍卖增量同步完成: 拉取={}, 新增={}, 更新={}, 截标={}, 清理={}",
                    summary.fetchedCount(), summary.insertedCount(), summary.updatedCount(),
                    summary.endedCount(), summary.purgedCount());
            return summary;
        } finally {
            syncing.set(false);
            if (refreshSchedule) {
                scheduleNext(LocalDateTime.now().plusHours(SYNC_INTERVAL_HOURS));
            }
        }
    }

    /**
     * 定时任务入口，捕获异常后仍保证继续调度下一小时任务。
     */
    private void runScheduledSync() {
        try {
            syncOngoingAuctions(true);
        } catch (Exception e) {
            log.error("当前拍卖定时同步失败，已保留旧快照等待下轮重试", e);
        }
    }

    /**
     * 翻页拉取全部当前在拍挂单并按拍卖ID去重。
     *
     * @return 去重后的挂单列表与快照时间
     */
    private FetchSnapshot fetchAllOngoingPages() {
        Map<Long, TornAuctionOngoingDO> deduped = new LinkedHashMap<>();
        TornOngoingAuctionDTO request = new TornOngoingAuctionDTO();
        LocalDateTime snapshotTime = null;
        int pageCount = 0;

        while (request != null && pageCount < MAX_PAGES) {
            TornAuctionListVO resp = tornApi.sendRequest(request, TornAuctionListVO.class);
            if (resp == null) {
                throw new BizException("拉取当前拍卖失败，Torn API 返回为空（第 " + (pageCount + 1) + " 页）");
            }
            if (snapshotTime == null) {
                snapshotTime = resolveSnapshotTime(resp);
            }
            appendPageItems(resp, deduped, snapshotTime);
            pageCount++;
            request = nextPageRequest(resp);
            if (request != null && pageCount < MAX_PAGES) {
                sleepBetweenPages();
            }
        }

        if (request != null) {
            log.warn("当前拍卖翻页达到上限 {} 页，已截断后续分页", MAX_PAGES);
        }
        LocalDateTime effectiveTime = snapshotTime == null ? LocalDateTime.now() : snapshotTime;
        return new FetchSnapshot(new ArrayList<>(deduped.values()), effectiveTime);
    }

    /**
     * 从首屏响应解析快照时间戳，缺失时回退当前系统时间。
     *
     * @param resp 首屏响应
     * @return 快照时间
     */
    private static LocalDateTime resolveSnapshotTime(TornAuctionListVO resp) {
        if (resp.getAuctionhouseTimestamp() != null && resp.getAuctionhouseTimestamp() > 0L) {
            return DateTimeUtils.convertToDateTime(resp.getAuctionhouseTimestamp());
        }
        return LocalDateTime.now();
    }

    /**
     * 转换单页挂单并按挂单ID去重。
     *
     * @param resp         单页响应
     * @param deduped      去重容器
     * @param snapshotTime 快照时间
     */
    private void appendPageItems(TornAuctionListVO resp,
                                 Map<Long, TornAuctionOngoingDO> deduped,
                                 LocalDateTime snapshotTime) {
        if (CollectionUtils.isEmpty(resp.getAuctionList())) {
            return;
        }
        for (TornAuctionVO vo : resp.getAuctionList()) {
            if (vo == null || vo.getItem() == null) {
                continue;
            }
            deduped.putIfAbsent(vo.getId(), vo.convert2OngoingDO(itemsManager, snapshotTime));
        }
    }

    /**
     * 从响应元数据构造下一页请求。
     *
     * @param resp 当前页响应
     * @return 下一页请求，无下一页时返回 null
     */
    private static TornOngoingAuctionDTO nextPageRequest(TornAuctionListVO resp) {
        if (resp.getMetadata() == null || resp.getMetadata().getLinks() == null) {
            return null;
        }
        String nextUrl = resp.getMetadata().getLinks().getNext();
        return StringUtils.hasText(nextUrl) ? TornOngoingAuctionDTO.fromNextUrl(nextUrl) : null;
    }

    /**
     * 按游戏内拍卖行规则（武器与护甲分别按截标时间升序每 10 条一页）计算页码。
     *
     * @param items 全量在拍挂单列表
     */
    static void assignGamePageNumbers(List<TornAuctionOngoingDO> items) {
        Comparator<TornAuctionOngoingDO> order = Comparator
                .comparing(TornAuctionOngoingDO::getEndTime)
                .thenComparing(TornAuctionOngoingDO::getId);
        List<TornAuctionOngoingDO> weapons = new ArrayList<>();
        List<TornAuctionOngoingDO> armors = new ArrayList<>();
        for (TornAuctionOngoingDO item : items) {
            if (TornConstants.ITEM_TYPE_WEAPON.equals(item.getItemType())) {
                weapons.add(item);
            } else {
                armors.add(item);
            }
        }
        assignSequentialPages(weapons, order);
        assignSequentialPages(armors, order);
    }

    /**
     * 对同一大类挂单排序并写入 1 起始页码。
     *
     * @param group 同类挂单列表
     * @param order 排序规则
     */
    private static void assignSequentialPages(List<TornAuctionOngoingDO> group,
                                              Comparator<TornAuctionOngoingDO> order) {
        group.sort(order);
        for (int index = 0; index < group.size(); index++) {
            group.get(index).setPageNo(index / GAME_PAGE_SIZE + 1);
        }
    }

    /**
     * 翻页间短暂休眠，避免触发 Torn API 瞬时限流。
     */
    private void sleepBetweenPages() {
        try {
            Thread.sleep(PAGE_INTERVAL_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 注册下一次定时同步任务。
     *
     * @param nextTime 下次执行时间
     */
    private void scheduleNext(LocalDateTime nextTime) {
        LocalDateTime effective = nextTime.isAfter(LocalDateTime.now())
                ? nextTime
                : LocalDateTime.now().plusHours(SYNC_INTERVAL_HOURS);
        taskService.updateTask(TASK_ID,
                () -> CompletableFuture.runAsync(this::runScheduledSync, virtualThreadExecutor),
                effective);
    }

    /**
     * 翻页拉取结果载体。
     *
     * @param items        去重后的在拍挂单列表
     * @param snapshotTime 快照时间
     */
    private record FetchSnapshot(List<TornAuctionOngoingDO> items, LocalDateTime snapshotTime) {
    }
}
