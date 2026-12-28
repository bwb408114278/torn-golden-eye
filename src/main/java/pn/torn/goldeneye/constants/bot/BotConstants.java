package pn.torn.goldeneye.constants.bot;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * Bot常量
 *
 * @author Bai
 * @version 1.9.10
 * @since 2025.07.22
 */
@NoArgsConstructor(access = AccessLevel.NONE)
public class BotConstants {
    public static final String ENV_PROD = "prod";
    /**
     * 异常: 无效的Key
     */
    public static final int EX_INVALID_KEY = 1001;

    /**
     * HP群号
     */
    public static final long GROUP_HP_ID = 1065981525L;
    /**
     * CCRC群号
     */
    public static final long GROUP_CCRC_ID = 966670136L;
    /**
     * SH群号
     */
    public static final long GROUP_SH_ID = 1015570409L;
    /**
     * BSU群号
     */
    public static final long GROUP_BSU_ID = 798645562L;
    /**
     * HTTP连接超时(毫秒)
     */
    public static final int HTTP_CONNECT_TIMEOUT_MS = 5_000;
    /**
     * HTTP响应读取超时(毫秒)
     */
    public static final int HTTP_READ_TIMEOUT_MS = 15_000;
}