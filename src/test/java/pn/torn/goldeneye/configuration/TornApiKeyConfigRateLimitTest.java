package pn.torn.goldeneye.configuration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pn.torn.goldeneye.configuration.ratelimit.TornApiRateLimiter;
import pn.torn.goldeneye.repository.dao.setting.TornApiKeyDAO;
import pn.torn.goldeneye.repository.model.setting.TornApiKeyDO;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Torn API Key 选择时优先避开已达单 Key 限流上限的测试
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.29
 */
@DisplayName("Torn API Key 选择避开限流 Key 测试")
class TornApiKeyConfigRateLimitTest {

    @Test
    @DisplayName("存在未达上限Key时_优先选择未达上限Key而非使用次数更少的受限Key")
    void getEnableKey_prefersRateAvailableKeyOverLessUsedLimitedKey() {
        TornApiKeyDAO keyDao = mock(TornApiKeyDAO.class);
        TornApiRateLimiter rateLimiter = mock(TornApiRateLimiter.class);
        when(keyDao.list()).thenReturn(List.of(
                buildKey(1L, 1000L, 0),
                buildKey(2L, 2000L, 5)));
        when(rateLimiter.isKeyAvailable("u:1000")).thenReturn(false);
        when(rateLimiter.isKeyAvailable("u:2000")).thenReturn(true);
        TornApiKeyConfig apiKeyConfig = new TornApiKeyConfig(keyDao, rateLimiter);
        apiKeyConfig.reloadKeyData();

        TornApiKeyDO selected = apiKeyConfig.getEnableKey();

        assertEquals(2L, selected.getId());
    }

    @Test
    @DisplayName("全部Key均达上限时_按原使用次数与ID顺序兜底")
    void getEnableKey_allRateUnavailable_fallsBackToLeastUsedKey() {
        TornApiKeyDAO keyDao = mock(TornApiKeyDAO.class);
        TornApiRateLimiter rateLimiter = mock(TornApiRateLimiter.class);
        when(keyDao.list()).thenReturn(List.of(
                buildKey(1L, 1000L, 5),
                buildKey(2L, 2000L, 1)));
        when(rateLimiter.isKeyAvailable("u:1000")).thenReturn(false);
        when(rateLimiter.isKeyAvailable("u:2000")).thenReturn(false);
        TornApiKeyConfig apiKeyConfig = new TornApiKeyConfig(keyDao, rateLimiter);
        apiKeyConfig.reloadKeyData();

        TornApiKeyDO selected = apiKeyConfig.getEnableKey();

        assertEquals(2L, selected.getId());
    }

    private TornApiKeyDO buildKey(long id, long userId, int useCount) {
        TornApiKeyDO key = new TornApiKeyDO();
        key.setId(id);
        key.setUserId(userId);
        key.setFactionId(100L);
        key.setApiKey("rw-test-key-" + id);
        key.setUseCount(useCount);
        key.setHasFactionAccess(true);
        return key;
    }
}
