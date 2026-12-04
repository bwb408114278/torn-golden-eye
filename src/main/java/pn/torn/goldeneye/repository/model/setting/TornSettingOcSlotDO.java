package pn.torn.goldeneye.repository.model.setting;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;
import pn.torn.goldeneye.repository.model.BaseDO;

import java.math.BigDecimal;

/**
 * Torn设置OC岗位表
 *
 * @author Bai
 * @version 1.9.8
 * @since 2025.08.21
 */
@Data
@EqualsAndHashCode(callSuper = false)
@TableName(value = "torn_setting_oc_slot", autoResultMap = true)
public class TornSettingOcSlotDO extends BaseDO {
    /**
     * ID
     */
    private Long id;
    /**
     * OC名称
     */
    private String ocName;
    /**
     * OC级别
     */
    private Integer rank;
    /**
     * 岗位编码
     */
    private String slotCode;
    /**
     * 岗位短编码
     */
    private String slotShortCode;
    /**
     * 成功率
     */
    private Integer passRate;
    /**
     * 权重占比
     */
    private Integer priority;
    /**
     * 大成功占比
     */
    private BigDecimal bestSuccess;
    /**
     * 是否核心岗位
     */
    private Boolean isCore;
    /**
     * 推荐标尺/DAG替补基准成功率
     */
    private Integer benchmarkPassRate;

    /**
     * 以帮派覆盖后的准入门槛生成配置副本。
     *
     * @param passRate 帮派覆盖后的准入门槛成功率
     * @return 覆盖准入门槛后的新配置副本
     */
    public TornSettingOcSlotDO overridePassRate(int passRate) {
        TornSettingOcSlotDO setting = new TornSettingOcSlotDO();
        setting.setId(this.id);
        setting.setOcName(this.ocName);
        setting.setRank(this.rank);
        setting.setSlotCode(this.slotCode);
        setting.setSlotShortCode(this.slotShortCode);
        setting.setPassRate(passRate);
        setting.setPriority(this.priority);
        setting.setBestSuccess(this.bestSuccess);
        setting.setIsCore(this.isCore);
        setting.setBenchmarkPassRate(this.benchmarkPassRate);
        return setting;
    }
}