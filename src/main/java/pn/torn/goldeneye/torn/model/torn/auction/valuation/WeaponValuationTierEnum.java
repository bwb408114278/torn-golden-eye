package pn.torn.goldeneye.torn.model.torn.auction.valuation;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 武器估值特效档位枚举
 *
 * @author Bai
 * @version 1.9.9
 * @since 2026.12.08
 */
@Getter
@AllArgsConstructor
public enum WeaponValuationTierEnum {
    /**
     * 低档
     */
    YELLOW("Yellow", "黄色", 1),
    /**
     * 中档
     */
    ORANGE("Orange", "橙色", 2),
    /**
     * 高档
     */
    RED("Red", "红色", 3);

    /**
     * 档位展示名，与模型 JSON 中的档位取值一致
     */
    private final String code;
    /**
     * 档位中文品质名
     */
    private final String label;
    /**
     * 档位权重，数值越大档位越高
     */
    private final int rank;

    /**
     * 按模型 JSON 中的档位键解析档位
     *
     * @param tierKey 模型 JSON 中的档位键，取值为 red、orange、yellow
     * @return 对应档位，键无法识别时返回 null
     */
    public static WeaponValuationTierEnum fromTierKey(String tierKey) {
        if ("red".equals(tierKey)) {
            return RED;
        }
        if ("orange".equals(tierKey)) {
            return ORANGE;
        }
        if ("yellow".equals(tierKey)) {
            return YELLOW;
        }
        return null;
    }

    /**
     * 按档位代码解析档位枚举
     *
     * @param code 档位代码，取值为 Red、Orange、Yellow
     * @return 对应档位，无法识别时返回 null
     */
    public static WeaponValuationTierEnum fromCode(String code) {
        for (WeaponValuationTierEnum tier : values()) {
            if (tier.code.equals(code)) {
                return tier;
            }
        }
        return null;
    }
}
