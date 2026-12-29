package pn.torn.goldeneye.base.torn;

import org.springframework.util.MultiValueMap;
import pn.torn.goldeneye.configuration.ratelimit.TornApiRequestPriority;

/**
 * Torn请求参数
 *
 * @author Bai
 * @version 1.10.0
 * @since 2025.07.22
 */
public interface TornReqParamV2 {
    /**
     * 请求路径
     *
     * @return 绝对路径
     */
    String uri();

    /**
     * 是否需要帮派权限
     *
     * @return true为是
     */
    boolean needFactionAccess();

    /**
     * 获取请求参数
     *
     * @return 请求参数
     */
    MultiValueMap<String, String> buildReqParam();

    /**
     * 请求优先级。
     *
     * @return 请求优先级，默认普通后台任务
     */
    default TornApiRequestPriority priority() {
        return TornApiRequestPriority.NORMAL;
    }
}