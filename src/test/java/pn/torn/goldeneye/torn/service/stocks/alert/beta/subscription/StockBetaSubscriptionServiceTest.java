package pn.torn.goldeneye.torn.service.stocks.alert.beta.subscription;

import com.baomidou.mybatisplus.extension.conditions.query.LambdaQueryChainWrapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import pn.torn.goldeneye.repository.dao.vip.VipNoticeConfigDAO;
import pn.torn.goldeneye.repository.model.user.TornUserDO;
import pn.torn.goldeneye.repository.model.vip.VipNoticeConfigDO;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * β策略换仓@提醒订阅服务测试,验证bit 64原子订阅/退订幂等、不触碰bit 1..32与有效名单归一化。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("β策略换仓@提醒订阅服务测试")
class StockBetaSubscriptionServiceTest {
    /**
     * 既有VipNoticeTypeEnum 1..32位全部置位后的掩码。
     */
    private static final int LEGACY_BITS_MASK = (1 << 6) - 1;
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 25);

    @Mock
    private VipNoticeConfigDAO vipNoticeConfigDao;

    @Test
    @DisplayName("订阅位为bit 64_与既有bit 1..32完全正交")
    void stockBetaRebalanceBit_isBit64AndOrthogonalToLegacyBits() {
        assertEquals(64, StockBetaSubscriptionService.STOCK_BETA_REBALANCE_BIT);
        assertEquals(1 << 6, StockBetaSubscriptionService.STOCK_BETA_REBALANCE_BIT);
        assertEquals(0, StockBetaSubscriptionService.STOCK_BETA_REBALANCE_BIT & LEGACY_BITS_MASK,
                "β订阅位不得与VipNoticeTypeEnum的bit 1..32重叠");
        assertEquals(0, StockBetaSubscriptionService.STOCK_BETA_REBALANCE_BIT & (64 - 1));
    }

    @Test
    @DisplayName("未订阅_原子开启bit 64并返回本次新订阅")
    void subscribe_notSubscribed_enablesBit64AndReturnsTrue() {
        TornUserDO user = user();
        VipNoticeConfigDO config = config(7L, 1 | 32);
        when(vipNoticeConfigDao.getOrCreate(user)).thenReturn(config);

        boolean result = service().subscribe(user);

        assertTrue(result, "此前未开启bit 64必须返回本次新订阅");
        verify(vipNoticeConfigDao).enableBit(7L, StockBetaSubscriptionService.STOCK_BETA_REBALANCE_BIT);
        verify(vipNoticeConfigDao, never()).disableBit(any(), anyInt());
        assertEquals(1 | 32, config.getEnableTypes(), "只传bit 64,不读改写其他提醒位");
    }

    @Test
    @DisplayName("已订阅_重复订阅幂等返回false且不重复写库")
    void subscribe_alreadySubscribed_isIdempotent() {
        TornUserDO user = user();
        VipNoticeConfigDO config = config(7L, StockBetaSubscriptionService.STOCK_BETA_REBALANCE_BIT | 4);
        when(vipNoticeConfigDao.getOrCreate(user)).thenReturn(config);

        boolean result = service().subscribe(user);

        assertFalse(result, "已开启bit 64时重复订阅必须幂等返回false");
        verify(vipNoticeConfigDao, never()).enableBit(any(), anyInt());
        assertEquals(StockBetaSubscriptionService.STOCK_BETA_REBALANCE_BIT | 4, config.getEnableTypes(),
                "重复订阅不得改变任何位");
    }

    @Test
    @DisplayName("enableTypes为null_视为未订阅并开启bit 64")
    void subscribe_nullEnableTypes_treatsAsNotSubscribed() {
        TornUserDO user = user();
        VipNoticeConfigDO config = config(8L, 0);
        config.setEnableTypes(null);
        when(vipNoticeConfigDao.getOrCreate(user)).thenReturn(config);

        boolean result = service().subscribe(user);

        assertTrue(result);
        verify(vipNoticeConfigDao).enableBit(8L, 64);
    }

    @Test
    @DisplayName("退订_已订阅时只清除bit 64并返回true")
    void unsubscribe_subscribed_disablesBit64AndReturnsTrue() {
        TornUserDO user = user();
        VipNoticeConfigDO config = config(7L, StockBetaSubscriptionService.STOCK_BETA_REBALANCE_BIT | 2);
        stubConfigQuery(config);
        doReturn(1).when(vipNoticeConfigDao).disableBit(7L, StockBetaSubscriptionService.STOCK_BETA_REBALANCE_BIT);

        boolean result = service().unsubscribe(user);

        assertTrue(result);
        verify(vipNoticeConfigDao).disableBit(7L, StockBetaSubscriptionService.STOCK_BETA_REBALANCE_BIT);
        verify(vipNoticeConfigDao, never()).enableBit(any(), anyInt());
        verify(vipNoticeConfigDao, never()).getOrCreate(any());
    }

    @Test
    @DisplayName("退订_bit 64未开启时幂等返回false且不写库")
    void unsubscribe_notSubscribed_returnsFalseWithoutDisabling() {
        TornUserDO user = user();
        stubConfigQuery(config(7L, 2 | 16));

        boolean result = service().unsubscribe(user);

        assertFalse(result, "未订阅或已退订时不得重复清除位");
        verify(vipNoticeConfigDao, never()).disableBit(any(), anyInt());
    }

    @Test
    @DisplayName("退订_配置行不存在时返回false且不写库")
    void unsubscribe_configMissing_returnsFalse() {
        TornUserDO user = user();
        stubConfigQuery(null);

        boolean result = service().unsubscribe(user);

        assertFalse(result);
        verify(vipNoticeConfigDao, never()).disableBit(any(), anyInt());
        verify(vipNoticeConfigDao, never()).enableBit(any(), anyInt());
    }

    @Test
    @DisplayName("退订_首次成功再次退订幂等返回false")
    void unsubscribe_twice_secondCallIsIdempotent() {
        TornUserDO user = user();
        VipNoticeConfigDO config = config(7L, StockBetaSubscriptionService.STOCK_BETA_REBALANCE_BIT | 8);
        stubConfigQuery(config);
        StockBetaSubscriptionService service = service();

        assertTrue(service.unsubscribe(user));
        config.setEnableTypes(config.getEnableTypes() & ~StockBetaSubscriptionService.STOCK_BETA_REBALANCE_BIT);
        assertFalse(service.unsubscribe(user), "二次退订必须幂等返回false");

        verify(vipNoticeConfigDao, times(1)).disableBit(7L, StockBetaSubscriptionService.STOCK_BETA_REBALANCE_BIT);
    }

    @Test
    @DisplayName("有效名单_过滤非正数并去重升序返回不可变列表")
    void listActiveSubscriberQqIds_filtersDeduplicatesSortsAndIsUnmodifiable() {
        List<Long> raw = new ArrayList<>(Arrays.asList(300L, -1L, 100L, 300L, 0L, null, 200L));
        when(vipNoticeConfigDao.selectActiveQqIdsByBit(64, TODAY)).thenReturn(raw);

        List<Long> active = service().listActiveSubscriberQqIds(TODAY);

        assertEquals(List.of(100L, 200L, 300L), active, "必须过滤非正数、去重并升序");
        verify(vipNoticeConfigDao).selectActiveQqIdsByBit(StockBetaSubscriptionService.STOCK_BETA_REBALANCE_BIT, TODAY);
        assertThrows(UnsupportedOperationException.class, () -> active.add(400L));
    }

    @Test
    @DisplayName("有效名单_包含永久VIP与长期VIP在内的全部启用bit 64订阅者")
    void listActiveSubscriberQqIds_includesPermanentVipSubscribers() {
        when(vipNoticeConfigDao.selectActiveQqIdsByBit(64, TODAY)).thenReturn(List.of(1001L, 1002L));

        List<Long> active = service().listActiveSubscriberQqIds(TODAY);

        assertEquals(List.of(1001L, 1002L), active,
                "永久VIP(endDate=null)已由Mapper口径纳入,服务层必须透传全部有效QQ号");
    }

    @Test
    @DisplayName("有效名单_DAO返回null或空时返回空不可变列表且不抛异常")
    void listActiveSubscriberQqIds_nullOrEmpty_returnsEmptyList() {
        StockBetaSubscriptionService service = service();
        when(vipNoticeConfigDao.selectActiveQqIdsByBit(64, TODAY)).thenReturn(null);

        List<Long> first = service.listActiveSubscriberQqIds(TODAY);
        assertTrue(first.isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> first.add(1L));

        List<Long> second = service.listActiveSubscriberQqIds(null);
        assertTrue(second.isEmpty());
    }

    private StockBetaSubscriptionService service() {
        return new StockBetaSubscriptionService(vipNoticeConfigDao);
    }

    @SuppressWarnings("unchecked")
    private LambdaQueryChainWrapper<VipNoticeConfigDO> stubConfigQuery(VipNoticeConfigDO config) {
        LambdaQueryChainWrapper<VipNoticeConfigDO> wrapper = mock(LambdaQueryChainWrapper.class);
        when(vipNoticeConfigDao.lambdaQuery()).thenReturn(wrapper);
        when(wrapper.eq(any(), any())).thenReturn(wrapper);
        when(wrapper.one()).thenReturn(config);
        return wrapper;
    }

    private TornUserDO user() {
        TornUserDO user = new TornUserDO();
        user.setId(10L);
        user.setQqId(10001L);
        return user;
    }

    private VipNoticeConfigDO config(Long id, int enableTypes) {
        VipNoticeConfigDO config = new VipNoticeConfigDO(10L, 10001L);
        config.setId(id);
        config.setEnableTypes(enableTypes);
        return config;
    }
}
