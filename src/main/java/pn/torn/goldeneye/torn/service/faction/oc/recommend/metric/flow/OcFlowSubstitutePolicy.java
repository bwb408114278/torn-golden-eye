package pn.torn.goldeneye.torn.service.faction.oc.recommend.metric.flow;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import pn.torn.goldeneye.repository.model.setting.TornSettingOcSlotDO;

/**
 * DAG空位的推荐标尺。
 *
 * @author Bai
 * @version 1.9.8
 * @since 2026.10.27
 */
@NoArgsConstructor(access = AccessLevel.NONE)
public final class OcFlowSubstitutePolicy {
    /**
     * 标尺合法取值下界（百分制）
     */
    private static final int MIN_BENCHMARK = 0;
    /**
     * 标尺合法取值上界（百分制）
     */
    private static final int MAX_BENCHMARK = 100;
    private static final double PERCENT = 100.0;

    /**
     * 计算具体岗位的替补成功率。
     *
     * @param requirement 岗位配置，读取通用OC维护的推荐标尺
     * @return 0~1的替补成功率；标尺为空或不在0~100内时返回null
     */
    public static Double substituteRate(TornSettingOcSlotDO requirement) {
        if (requirement == null || requirement.getBenchmarkPassRate() == null) {
            return null;
        }
        int benchmark = requirement.getBenchmarkPassRate();
        if (benchmark < MIN_BENCHMARK || benchmark > MAX_BENCHMARK) {
            return null;
        }
        return benchmark / PERCENT;
    }
}
