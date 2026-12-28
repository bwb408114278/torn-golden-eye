package pn.torn.goldeneye.configuration.property;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 项目属性
 *
 * @author Bai
 * @version 1.9.11
 * @since 2025.07.10
 */
@Data
@Component
@ConfigurationProperties(prefix = "project")
public class ProjectProperty {
    /**
     * 当前环境
     */
    private String env;
    /**
     * 群号
     */
    private long groupId;
    /**
     * VIP群ID
     */
    private long vipGroupId;
    /**
     * VIP提醒群ID
     */
    private long vipNoticeGroupId;
    /**
     * 免费入口群ID
     */
    private long vipEntryGroupId;
    /**
     * 扫描的Token
     */
    private String scanVipToken;
    /**
     * 管理员ID
     */
    private List<Long> adminId;
    /**
     * 外部武器估值模型目录（默认相对工作目录 valuation，目录内存在 valuation-manifest.json 时优先加载并支持热刷新）
     */
    private String valuationDir = "valuation";
}