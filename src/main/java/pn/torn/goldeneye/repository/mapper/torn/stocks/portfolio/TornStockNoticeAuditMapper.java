package pn.torn.goldeneye.repository.mapper.torn.stocks.portfolio;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockNoticeAuditDO;
import pn.torn.goldeneye.torn.service.stocks.alert.notice.NoticePayloadFinalizeCommand;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Torn股票通知审计数据库访问层
 * <p>
 * 发送入口必须具备数据库级领取与幂等语义:可发送通知的读取、领取、冻结与终态回写全部以
 * {@code send_status} 状态迁移和 {@code claim_token} 为条件,未领取成功者不得调用Bot,
 * 旧领取者不得覆盖新状态。
 * <p>
 * α换仓关联组以{@code rebalanceAssociationId}为组边界:组级领取、成功、失败与异常收敛都必须
 * 在单条SQL内完成"两腿全部满足条件才更新,否则更新0行",禁止先更新一腿再由Java猜测另一腿。
 * <p>
 * 通知生命周期时间一律由调用方传入 {@code businessNow}(业务时区:{@code Asia/Shanghai}),
 * 不再由SQL隐式使用 {@code CURRENT_TIMESTAMP},避免应用、容器与数据库时区不一致。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.07.24
 */
@Mapper
public interface TornStockNoticeAuditMapper extends BaseMapper<TornStockNoticeAuditDO> {

    /**
     * 查询可发送通知(PENDING或可重发的FAILED_RETRYABLE且未达尝试上限)。
     * <p>
     * 一次调度的全部发送均从本查询开始;是否真正可发送由后续原子领取决定,
     * 因此本查询不构成互斥,禁止依据查询结果直接调用Bot。
     * 可重发通知必须已满重发间隔:上次尝试时间晚于{@code retryBefore}的FAILED_RETRYABLE
     * 仍处于失败冷却期,不进入本轮待发送集合。
     * α换仓关联组中组状态已进入终态({@code SENT}/{@code FAILED_FINAL}/{@code INCONSISTENT})的腿
     * 不再进入待发送集合,避免组级异常终态被普通发送查询再次投递。
     *
     * @param retryBefore 可重发时间上界(含),上次尝试时间不晚于该值的FAILED_RETRYABLE通知才可发送
     * @return 可发送通知列表(按ID升序)
     */
    List<TornStockNoticeAuditDO> selectSendableNotices(@Param("retryBefore") LocalDateTime retryBefore);

    /**
     * 按换仓关联标识读取该α换仓关联组的完整通知集合(不限发送状态)。
     * <p>
     * 发送前必须能读取关联组的完整通知集合:只依赖当前内存中的PENDING子集无法判断缺腿、
     * 重复腿、字段冲突和一腿已进入终态的部分完成状态。
     *
     * @param rebalanceAssociationId 换仓关联标识(固定格式{@code ALPHA_REBALANCE:{rebalanceDecisionId}})
     * @return 该关联组全部未删除通知(按ID升序);不存在时返回空列表
     */
    List<TornStockNoticeAuditDO> selectByRebalanceAssociationId(@Param("rebalanceAssociationId") String rebalanceAssociationId);

    /**
     * 按摘要日期与通知类型读取唯一通知审计行。
     * <p>
     * 年度报告以{@code (summary_date, notice_type)}为幂等键:重跑时先回读既有行复用其通知ID与冻结正文,
     * 避免因唯一索引冲突中断年度结算事务。
     *
     * @param summaryDate 摘要日期(被结算年最后一日)
     * @param noticeType  通知类型编码
     * @return 通知审计行;不存在时返回null
     */
    TornStockNoticeAuditDO selectBySummaryDateAndType(@Param("summaryDate") LocalDate summaryDate,
                                                      @Param("noticeType") String noticeType);

    /**
     * 按摘要日期、通知类型与α相位轨道编码读取唯一通知审计行。
     * <p>
     * α继续持有通知以{@code (summary_date, track_code)}为幂等键:同一决策业务日的同一轨道
     * 重放或轮次重试时先回读既有行复用其通知ID与冻结正文,避免唯一索引冲突中断轮次事务。
     *
     * @param summaryDate 摘要日期(该通知为决策业务日)
     * @param noticeType  通知类型编码
     * @param trackCode   α相位轨道编码
     * @return 通知审计行;不存在时返回null
     */
    TornStockNoticeAuditDO selectBySummaryDateTypeAndTrack(@Param("summaryDate") LocalDate summaryDate,
                                                           @Param("noticeType") String noticeType,
                                                           @Param("trackCode") String trackCode);

    /**
     * 按关联批次与通知类型读取唯一通知审计行。
     * <p>
     * β建仓/β换仓通知以{@code (batch_id, notice_type)}为幂等键(由唯一索引
     * {@code uk_stock_notice_audit_batch_type}兜底):轮次重试或进程恢复时先回读既有行,
     * 已存在则直接跳过,避免重复写入同一条β通知。
     *
     * @param batchId    关联批次ID(β建仓/β换仓为新仓批次ID)
     * @param noticeType 通知类型编码
     * @return 通知审计行;不存在时返回null
     */
    TornStockNoticeAuditDO selectByBatchIdAndType(@Param("batchId") Long batchId,
                                                  @Param("noticeType") String noticeType);

    /**
     * 原子领取一批通知:置为SENDING、写入领取标识与领取时间并累计一次发送尝试。
     * <p>
     * 只有 {@code PENDING}/{@code FAILED_RETRYABLE} 且未达尝试上限的通知可被领取;
     * {@code FAILED_RETRYABLE} 还必须距上次尝试已满重发间隔(上次尝试时间不晚于{@code retryBefore}),
     * 未满冷却期的通知不参与本次领取;
     * 返回更新行数,调用方必须校验行数等于期望通知数,行数不足时禁止调用Bot。
     *
     * @param noticeIds   通知ID列表
     * @param claimToken  本次领取标识
     * @param businessNow 本次发送编排的统一业务时间
     * @param retryBefore 可重发时间上界(含),上次尝试时间晚于该值的FAILED_RETRYABLE通知不可领取
     * @return 实际领取行数
     */
    int claimByIds(@Param("noticeIds") List<Long> noticeIds,
                   @Param("claimToken") String claimToken,
                   @Param("businessNow") LocalDateTime businessNow,
                   @Param("retryBefore") LocalDateTime retryBefore);

    /**
     * 以换仓关联标识为单位原子领取α换仓关联组的两腿。
     * <p>
     * 组边界必须完整:仅当关联组恰好包含两条α换仓腿,两腿同时处于可领取状态、都未达尝试上限、
     * 尝试次数完全相同,且两腿组状态按兼容口径一致(NULL与PENDING视为同一待发送口径)时,
     * 才在同一条SQL内一次领取两腿并写入组状态SENDING;任一条件不满足时更新0行,调用方禁止调用Bot。
     * 已SENT、已达上限、尝试次数分叉或组状态不一致的腿不会被领取,避免组内事实分叉继续进入发送流程。
     * <p>
     * 可领取口径同时要求两腿距上次尝试已满重发间隔(上次尝试时间不晚于{@code retryBefore}),
     * 处于失败冷却期的腿不可领取。
     *
     * @param rebalanceAssociationId 换仓关联标识
     * @param claimToken             本次领取标识
     * @param businessNow            本次发送编排的统一业务时间
     * @param retryBefore            可重发时间上界(含),两腿上次尝试时间晚于该值时不可领取
     * @return 实际领取行数;完整组为2,否则为0
     */
    int claimByRebalanceAssociationId(@Param("rebalanceAssociationId") String rebalanceAssociationId,
                                      @Param("claimToken") String claimToken,
                                      @Param("businessNow") LocalDateTime businessNow,
                                      @Param("retryBefore") LocalDateTime retryBefore);

    /**
     * 将本次领取成功的通知标记为已发送(SENT)。
     * <p>
     * 只能回写本领取者持有的SENDING通知:状态与领取标识必须同时匹配,
     * 旧领取者或被恢复的通知不会被覆盖。
     *
     * @param noticeIds   通知ID列表
     * @param claimToken  本次领取标识
     * @param businessNow 本次发送编排的统一业务时间
     * @return 更新行数
     */
    int markSentByIds(@Param("noticeIds") List<Long> noticeIds,
                      @Param("claimToken") String claimToken,
                      @Param("businessNow") LocalDateTime businessNow);

    /**
     * 将本次领取成功的通知标记为发送失败。
     * <p>
     * 未达总尝试上限写入FAILED_RETRYABLE(后续调度自动重发),达到上限写入FAILED_FINAL(终态);
     * 只能回写本领取者持有的SENDING通知。
     *
     * @param noticeIds    通知ID列表
     * @param claimToken   本次领取标识
     * @param errorMessage 失败原因
     * @param businessNow  本次发送编排的统一业务时间
     * @return 更新行数
     */
    int markSendFailedByIds(@Param("noticeIds") List<Long> noticeIds,
                            @Param("claimToken") String claimToken,
                            @Param("errorMessage") String errorMessage,
                            @Param("businessNow") LocalDateTime businessNow);

    /**
     * 将不可自动重发的通知直接置为最终失败(FAILED_FINAL)人工核验终态。
     * <p>
     * 用于关联批次不存在、α换仓通知缺少关联标识等不可解释状态:不调用Bot,也不进入自动重发。
     *
     * @param noticeIds    通知ID列表
     * @param errorMessage 人工核验原因
     * @param businessNow  本次发送编排的统一业务时间
     * @return 更新行数
     */
    int markFinalByIds(@Param("noticeIds") List<Long> noticeIds,
                       @Param("errorMessage") String errorMessage,
                       @Param("businessNow") LocalDateTime businessNow);

    /**
     * 释放本次领取:把本领取标识持有且仍未回写的SENDING通知退回可重发/最终失败状态。
     * <p>
     * 领取不完整(并发流程已持有部分通知)时调用,保证未调用Bot的通知不停留在SENDING等待租约;
     * 已回写SENT/终态的通知不会被本语句影响。
     * <p>
     * 普通通知只更新{@code send_status};α换仓组只在本领取标识能够证明持有完整两腿
     * (恰好两腿、两腿均SENDING、两腿组状态均SENDING、两腿均属本领取标识、两腿尝试次数相同)时,
     * 才在同一条SQL内同步写入两腿{@code send_status}与{@code rebalance_group_status}。
     * 任一条件不满足时组分支更新0行:不得只更新其中一腿,也不得覆盖其他领取标识持有的行,
     * 更不允许组状态停留在SENDING而腿状态已经变为失败状态。
     *
     * @param claimToken  本次领取标识
     * @param businessNow 本次发送编排的统一业务时间
     * @return 释放的通知行数
     */
    int releaseClaim(@Param("claimToken") String claimToken,
                     @Param("businessNow") LocalDateTime businessNow);

    /**
     * 在发送前逐条冻结最终文本与载荷哈希。
     * <p>
     * 每条通知业务payload不同,必须逐条更新,禁止用一份payload覆盖整个noticeIds集合;
     * 只能冻结本领取者持有的SENDING通知(状态与领取标识同时匹配)。
     *
     * @param commands    逐条通知的最终payload冻结命令
     * @param businessNow 本次发送编排的统一业务时间
     * @return 实际更新行数
     */
    int finalizePayload(@Param("commands") List<NoticePayloadFinalizeCommand> commands,
                        @Param("businessNow") LocalDateTime businessNow);

    /**
     * 恢复领取租约超时仍未回写的通知。
     * <p>
     * 领取成功者进程崩溃或回写异常时通知会停留在SENDING:超过租约后按"结果未知"处理,
     * 未达上限恢复为FAILED_RETRYABLE等待自动重发,达到上限恢复为FAILED_FINAL终态。
     * <p>
     * 普通通知严格使用{@code claim_time < staleBefore}(相等时不恢复),并且不匹配任何携带换仓关联
     * 事实的通知,避免先恢复α换仓组的一条腿再由另一条路径补组状态。
     * α换仓组只恢复能够证明属于同一次租约的完整组(恰好两腿、两腿均SENDING、两腿组状态均SENDING、
     * 两腿领取标识相同、两腿领取时间均早于{@code staleBefore}、两腿尝试次数相同),
     * 并在同一条SQL内同步写入两腿{@code send_status}与{@code rebalance_group_status}。
     * 组成员缺失、领取者不同、尝试次数分叉或状态已被其他流程改变时更新0行,
     * 不得按单腿事实猜测组状态,该组保留给下一轮安全判断或人工核验。
     *
     * @param staleBefore 租约截止时间,领取时间早于该值的SENDING通知视为失效
     * @param businessNow 本次发送编排的统一业务时间
     * @return 恢复的通知行数
     */
    int recoverStaleClaims(@Param("staleBefore") LocalDateTime staleBefore,
                           @Param("businessNow") LocalDateTime businessNow);

    /**
     * 判断是否存在待发送或可重发的通知。
     *
     * @return 存在可发送通知(含待恢复的SENDING)返回true;否则false
     */
    boolean existsSendableNotices();

    /**
     * 组级原子成功回写:两腿在同一SQL语义内进入{@code SENT}与组状态{@code SENT}。
     * <p>
     * 条件同时要求关联组恰好两条腿、两腿{@code claim_token}均等于本次领取标识、
     * 两腿均为{@code SENDING}且组状态均为{@code SENDING}:
     * 两腿全部满足才更新2行,否则更新0行。返回0不得被解释为"没有变化的成功",
     * 返回1属于数据库或契约异常,调用方必须读取组状态并持久化收敛。
     *
     * @param rebalanceAssociationId 换仓关联标识
     * @param claimToken             本次领取标识
     * @param businessNow            本次发送编排的统一业务时间(写入sent_at与update_time)
     * @return 实际更新行数;完整组为2,否则为0
     */
    int markRebalanceGroupSent(@Param("rebalanceAssociationId") String rebalanceAssociationId,
                               @Param("claimToken") String claimToken,
                               @Param("businessNow") LocalDateTime businessNow);

    /**
     * 组级原子失败回写:两腿与组状态在同一次数据库语义内得到同一失败结果。
     * <p>
     * 只有两腿均为本领取者持有的{@code SENDING}、关联组恰好两条腿且两腿尝试次数相同时才更新,
     * 否则更新0行;若两腿尝试次数不同,说明组事实已不一致,调用方必须走异常收敛而不是猜测重试次数。
     * 未达总尝试上限写{@code FAILED_RETRYABLE},达到上限写{@code FAILED_FINAL},
     * 两腿的{@code send_status}与{@code rebalance_group_status}取同一结果。
     *
     * @param rebalanceAssociationId 换仓关联标识
     * @param claimToken             本次领取标识
     * @param errorMessage           实际发送失败原因
     * @param businessNow            本次发送编排的统一业务时间
     * @return 实际更新行数;完整组为2,否则为0
     */
    int markRebalanceGroupFailed(@Param("rebalanceAssociationId") String rebalanceAssociationId,
                                 @Param("claimToken") String claimToken,
                                 @Param("errorMessage") String errorMessage,
                                 @Param("businessNow") LocalDateTime businessNow);

    /**
     * 组级异常终态收敛(当前流程持有组):仅在本流程仍能证明持有该关联组时写入人工核验终态。
     * <p>
     * 非{@code SENT}腿写{@code FAILED_FINAL},已确认发送成功的腿保持{@code SENT}不被降级,
     * 两腿组状态统一写为传入的{@code groupStatus}({@code FAILED_FINAL}或{@code INCONSISTENT}),
     * 并持久化组级原因。
     * <p>
     * 必须同时满足:关联组恰好两腿、不存在其他{@code claimToken}持有的{@code SENDING}腿、
     * 每条非{@code SENT}腿仍为{@code SENDING}且{@code claim_token}等于本次领取标识、
     * 组状态仍为{@code SENDING}。任一条件不满足(其他流程接管、组已终态或状态已变化)时更新0行,
     * 禁止按关联标识无条件覆盖SENDING行,也禁止把Bot成功结果改写成可重试后再次投递。
     *
     * @param rebalanceAssociationId 换仓关联标识
     * @param claimToken             本次领取标识
     * @param groupStatus            目标组状态(FAILED_FINAL或INCONSISTENT)
     * @param groupError             组级异常原因
     * @param businessNow            本次发送编排的统一业务时间
     * @return 实际更新行数;无所有权证明、组不存在或已确认成功时为0
     */
    int convergeOwnedRebalanceGroup(@Param("rebalanceAssociationId") String rebalanceAssociationId,
                                    @Param("claimToken") String claimToken,
                                    @Param("groupStatus") String groupStatus,
                                    @Param("groupError") String groupError,
                                    @Param("businessNow") LocalDateTime businessNow);

    /**
     * 组级异常终态收敛(无持有者):只在组内不存在任何发送流程持有的SENDING状态时收敛。
     * <p>
     * 用于缺腿、重复腿、字段冲突等领取前结构异常,以及无持有者的失败回写收敛:
     * 非{@code SENT}腿写{@code FAILED_FINAL},已确认发送成功的腿不被降级,
     * 组状态统一写为传入的{@code groupStatus}并持久化组级原因。
     * <p>
     * 组内存在{@code send_status=SENDING}的腿、存在{@code rebalance_group_status=SENDING}的可解释
     * 持有状态,或组已确认成功(存在组状态{@code SENT}的腿)时更新0行并停止本次收敛,
     * 禁止按关联标识覆盖其他流程持有的组。
     *
     * @param rebalanceAssociationId 换仓关联标识
     * @param groupStatus            目标组状态(FAILED_FINAL或INCONSISTENT)
     * @param groupError             组级异常原因
     * @param businessNow            本次发送编排的统一业务时间
     * @return 实际更新行数;组被持有、组不存在或已确认成功时为0
     */
    int convergeUnclaimedRebalanceGroup(@Param("rebalanceAssociationId") String rebalanceAssociationId,
                                        @Param("groupStatus") String groupStatus,
                                        @Param("groupError") String groupError,
                                        @Param("businessNow") LocalDateTime businessNow);
}
