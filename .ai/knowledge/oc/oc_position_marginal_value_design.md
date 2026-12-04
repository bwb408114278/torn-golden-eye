# OC 岗位边际价值（ΔV）设计方案

## 1. 文档信息

- **文档类型：** 长期技术实施方案（评分层）
- **适用项目：** Golden-Eye 1.9.x
- **适用功能：** `OC推荐` / `OC分配`
- **关联业务基线：** `.ai/knowledge/oc/oc_recommend_mixing_baseline.md`
- **前置技术方案：** `.ai/knowledge/oc/oc_recommend_mixing_technical_design.md`
- **设计状态：** v0.11 核心标记与推荐标尺解耦、同队/跨队核心大众分层修正已实施并完成聚焦单测与三帮只读回放；待技术专家 Review
- **风险等级：** L3（收益口径、成员资源占用、链式人天、配置表新增）
- **维护纪律：** 每轮结论必须写回；被推翻的试算不得继续冒充当前口径

### 1.1 当前版本结论（先读这里）

1. **替补标尺不按历史填充中位数，不按 `slot_short_code` 合并。** 每个具体 `slot_code` 独立取值。
2. **（v0.11 修订）核心标记与推荐标尺改为 `torn_setting_oc_slot` 显式维护（`is_core` + `benchmark_pass_rate`），与准入门槛彻底解耦，帮派覆盖表只覆盖 `pass_rate`、不改写核心标记和标尺。** 整 5 分档初值：r7 核心 70 / 大众 65（WoO Engineer#1 70）；r8 核心 70 / 大众 70（StD Driver#1 65）；r9 核心 70 / 大众 65；r10 核心 65 / 大众 60；r1~6 非核心且标尺为 NULL。
3. DAG 继续使用逐岗位真实结构；两个同名短码的不同坑位不得合并，因为它们参与的 CHECK、路径和边际敏感度不同。
4. `ΔV` 负责最高胜任层级锚定、同时间同rank同岗位类型时的跨OC决胜，以及同一 `ocId` 同类岗位内选坑；不得把全池直接按ΔV金额排序。
5. 现有队伍跨OC先比较真实 `readyTime`，长期单位人天产出×紧迫度仅留诊断。有效层级为 `rank+核心标记`，7级核心与8级大众同层；同rank核心岗有8小时容差，新队位于2~3小时。
6. v0.8三名真实用户全空场景首选变为：3359579 → CP `Imitator#1`；2554043 → Hostile `Muscle#1`；3973672 → WoO `Looter#1`。这些变化分别由跨OC ΔV、同ocId ΔV和同时间ΔV驱动，旧首选保留在第7章作历史对照。
7. 生产推荐与分配已接入同一套 DAG 边际和排序；`OcBannedNoticeService`、`OC新队` 规划器和分钱系数表未修改。
8. v0.9在严格准入后增加大锅饭候选分层：有可填大锅饭岗位时只看这些候选，没有才下探；非大锅饭当前队不阻挡跳入大锅饭，后续DAG与排序不变。
9. v0.10同队换岗先把原岗还原为标尺空位，再比较保持与真实移动；当前最佳/并列不推荐，存在更优换岗才保留备选。同队不比较readyTime，理由写“队内换岗”。
10. v0.11同OC内不再允许大众岗在主推荐区凭低标尺红利反超核心岗：`MAIN_GROUP` 内先核心后大众再按ΔV；`NEGATIVE_GROUP`（及 `ABOVE_ANCHOR_GROUP`）内同OC与跨OC均大众优先于核心且取消跨OC 8小时核心容差。

### 1.2 修订记录

| 版本 | 日期 | 变更 |
|---|---|---|
| v0.1~v0.5 | 2026-10-26 ~ 2026-10-27 | 历史试算：纯 ΔV 跨 OC、历史填充中位、按短码合并标尺、ΔV 负值整级沉底等，均被后续真实数据推翻；不得再作为实施依据 |
| **v0.6** | **2026-10-27** | **重新精读业务基线、DAG 文档、求值器与回测代码后重写：固定逐坑标尺；复核 8 支 OC 全网真实阵容；按结局奖励计算 ΔV；新增核心胜任等级锚点；跨 OC 恢复 R6；三名用户完整顺序试算通过** |
| **v0.7** | **2026-10-27** | **用户确认方案并实施：DO/Graph承载rewardValue；新增分结局估值、固定标尺、链值和候选ΔV；推荐/分配接入最高胜任等级；展示分与完整顺序单调不减；补Lock Stock幂等链初始化；长期基线v2.8同步；真实DAG边际与推荐回放通过** |
| **v0.8** | **2026-10-29** | **生产时间场景驱动重构：撤销R6跨OC主排序；真实readyTime优先，核心同rank容差8h，新队2~3h；有效层级=rank+核心；同时间同层级用ΔV，同ocId按ΔV选坑；空位数只做时间并列决胜；展示分支持并列；分配推进24h进入下一人排序；长期基线v2.9同步** |
| **v0.9** | **2026-10-31** | **shimri低级队实例驱动候选分层：严格准入后优先大锅饭，无可填大锅饭岗位才下探；推荐与分配一致；非大锅饭baseline在有大锅饭候选时清除；shimri真实回放转为7级WoO/BftP；长期基线v2.10同步** |
| **v0.10** | **2026-11-03** | **Simon同队往返实例驱动真实移动：原岗腾空并与换岗共用DAG基准；当前最佳不推荐，有更优换岗才留备选；Thief#2公平实测优于Muscle#3且生产入口不再反推；同队理由改为队内换岗；长期基线v2.11同步** |
| **v0.11** | **2026-12-04** | **BftP核心/大众错配与多帮派覆盖漂移驱动解耦：`torn_setting_oc_slot` 新增 `is_core` 与 `benchmark_pass_rate`（整5分档初值，帮派表仅覆写准入门槛）；`OcFlowSubstitutePolicy` 与 `OcRecommendRanker` 改为严格读显式字段；同OC主推荐区核心优先、负边际区同/跨OC均大众优先且取消核心8h容差；长期基线v2.12、技术方案v1.10同步** |

---

## 2. 不可动业务边界

1. 推荐目标是让帮派赚更多钱，不是分钱公平；个人分钱与帮派排序分开。
2. 核心岗正常情况下应由 70 以上的人填；65/60/55 门槛包含救急防停转含义，不代表理想水位。
3. 不满核心水位的人去大众岗，或低一级 OC 核心岗带新人；不同等级错峰，不挤同一层。
4. 9 级链式失败代价高，但不得跨等级统一绝对分数线；当前标尺规则是 9 级直接取各自门槛。
5. 链式前置 `Stacking the Deck / Lock Stock / Manifest Cruelty / Gone Fission` 无自有收益，成功收益在后置 OC；不做大成功分级。
6. 结局奖励写 `torn_setting_oc_flow_node.reward_value`，不建独立结局表，不写 `label`。
7. 严格准入不变：同一（OC、等级、岗位短码）必须有实测记录且达到岗位门槛；无记录不可填。
8. 同一OC多个空位逐条参与排序；负ΔV只后置不因符号过滤。已在本队时先判优：当前最佳/并列不输出换岗，存在更优岗位时其余空位保留为备选。
9. 不改 `OcBannedNoticeService`、`OC新队` 规划器和分钱系数表。

---

## 3. 当前计算口径

### 3.1 逐坑替补标尺

```text
rank 7/8 且 requirement >= 65（核心）：substitute = min(85, requirement + 5)
rank 7/8 且 requirement <= 60（大众）：substitute = min(85, requirement + 10)
rank 9：                              substitute = min(85, requirement)
```

- 粒度固定为 `(OC, rank, slot_code)`。
- 不读取历史填充中位数，不按 `slot_short_code` 合并，不叠加 priority、人口分位或额外能力档。
- 当前 42 个候选岗位的最高标尺为 70，85 上限只是保留原规则的防御边界。

### 3.2 DAG 基线与个人边际

对每个候选分别构造基准队伍；只改变当前坑位，其他坑位保持标尺：

```text
base[s]       = substitute(s) / 100
S0 / V0       = DAG(base)
S1 / V1       = DAG(base，但当前候选坑位换成成员实测 pass_rate / 100)
ΔV(m, s)      = V1 - V0
```

普通 OC 使用分结局期望奖励：

```text
V = Σ（每个 GOOD_END 的到达概率 × 该结局 reward_value）
```

BAD_END 奖励为 0。不能再用 `ΔS × OC平均奖励` 冒充分结局结果。

**一个完整实例（3359579 → BTB `Thief#2`）：** 其他岗位保持标尺，当前坑由 70 换成他的 71。DAG 总成功率从 77.3778% 升到 77.8707%（+0.4929 点）；逐结局奖励加权后的队伍期望收益从 259.2006M 升到 260.8004M，所以 `ΔV = +1.5998M/期`。这计算的是“他加入”相对“70 分标尺替补加入”的期望差，不是个人分成，也不是必定多赚。

### 3.3 链式前置

以 Stacking the Deck → Ace in the Hole 为例：

```text
chainValue(Ace) = V0(Ace)
V(StD)          = S(StD) × chainValue(Ace)
ΔV(StD, s)      = [S1(StD) - S0(StD)] × chainValue(Ace)
```

本次固定标尺下：

| 链 | 计算 | 链级期望价值 | 链人天 | 单位人天 |
|---|---|---:|---:|---:|
| StD → Ace | 75.95% × 307.306M | 233.385M | (4+5)×6=54 | 4.322M |
| Lock Stock → Hostile | 74.68% × 450.401M | 336.370M | (5+6)×6=66 | 5.097M |

前置岗位不展示个人收益；链级单位人天只用于长期效率诊断，不再决定现有队伍的跨OC顺序。

### 3.4 核心胜任层级锚点

仅用 ΔV 的正负确定推荐层级，不直接把ΔV金额作为全池唯一排序键：

```text
tier(c)   = rank(c) + (核心岗 ? 1 : 0)       // 7级核心 = 8级大众
Rcore     = 存在“核心岗且 ΔV >= 0”候选的最高 tier
Rpositive = 存在“任意岗位且 ΔV >= 0”候选的最高 tier
锚点 R    = Rcore；若不存在则 Rpositive；若仍不存在则最高可填 tier
```

候选分三组，全部保留：

| 组 | 条件 | 含义 |
|---|---|---|
| 主推荐 | `tier <= R && ΔV >= 0` | 锚定层级及以下、不会比标尺替补差 |
| 后置 | `tier <= R && ΔV < 0` | 救急候选，仍输出 |
| 高层级后置 | `tier > R` | 不能仅凭大众岗把成员推到尚未胜任核心岗的层级 |

### 3.5 每组内部排序

**同一 `ocId` 内（v0.11 修订）：**

```text
MAIN_GROUP：核心岗优先于大众岗 → 同类岗位内 ΔV 降序 → 相同则业务并列 → slotId仅作稳定输出
NEGATIVE_GROUP / ABOVE_ANCHOR_GROUP：大众岗优先于核心岗 → 同类岗位内 ΔV 降序 → 相同则业务并列
```

撤销原「同OC内大众岗可凭更高ΔV反超核心岗」；同名不同 `ocId` 是不同队伍，跨OC在 `NEGATIVE_GROUP` 下亦取消核心8小时容差且同时间同rank大众优先于核心。

**不同 `ocId` 之间：**

```text
1. 同rank核心/大众不同：核心readyTime减8小时后比较；其他候选直接比真实readyTime
2. 已停转按实际停转先后，停得久者优先；不得把已停转统一截成0
3. 新队放入2~3小时之间的独立时间层（实现取2.5小时）
4. 时间相同：tier 降序
5. tier相同且rank/核心类型也相同：ΔV 降序，V1不直接跨OC决胜
6. 仍相同：剩余空位数升序，加入即满员优先
7. 最后按ocId / slotId稳定输出，但不改变业务并列
```

核心8小时容差来自用户逐组确认：核心6小时仍优于大众1小时，核心12小时被反超；核心8/大众6与核心14/大众12仍由核心优先。
真实时间精确到现有 `LocalDateTime` 可表达的分钟/秒，不使用小时桶。后续链等待不直接扣减当前OC排序。

### 3.6 百分制展示

R6对数分只保留为长期效率诊断。最终展示分按业务优先级序号生成：`max(1, 100 - priority)`，其中 `priority` 从0开始。
业务并列候选同分，展示分与最终顺序单调不减；不再使用「分组/rank/核心/R6」固定带宽，也不承诺同一候选跨请求固定分数。

---

## 4. 全部目标岗位标尺

| OC | 逐坑标尺（门槛 → 标尺；核=核心，众=大众） |
|---|---|
| r7 Blast from the Past | Bomber#1 65→70核；Engineer#1 65→70核；Muscle#1 65→70核；Hacker#1 55→65众；Picklock#1 55→65众；Picklock#2 55→65众 |
| r7 Window of Opportunity | Looter#2 65→70核；Muscle#1 65→70核；Muscle#2 65→70核；Engineer#1 60→70众；Looter#1 55→65众 |
| r7 Cleared for Takeoff | Assassin#1 65→70核；Imitator#1 65→70核；Interrogator#1 65→70核；Lookout#1 55→65众；Pickpocket#1 55→65众；Techie#1 55→65众 |
| r8 Break the Bank | Muscle#1 65→70核；Muscle#3 65→70核；Robber#1 65→70核；Thief#2 65→70核；Muscle#2 60→70众；Thief#1 60→70众 |
| r8 Clinical Precision | Imitator#1 65→70核；Assassin#1 60→70众；Cat Burglar#1 60→70众；Cleaner#1 60→70众 |
| r8 Stacking the Deck | Imitator#1 65→70核；Cat Burglar#1 60→70众；Hacker#1 60→70众；Driver#1 55→65众 |
| r9 Ace in the Hole | Hacker#1 65→65核；Imitator#1 65→65核；Muscle#2 65→65核；Driver#1 60→60众；Muscle#1 60→60众 |
| r9 Hostile Takeover | Cat Burglar#1 65→65核；Engineer#1 65→65核；Negotiator#1 65→65核；Hacker#1 60→60众；Kidnapper#1 60→60众；Muscle#1 60→60众 |

### 4.1 标尺下的 DAG 基线

| OC | S0 | 分结局期望价值 V0 |
|---|---:|---:|
| Blast from the Past | 69.48% | 102.944M |
| Window of Opportunity | 73.66% | 61.641M |
| Cleared for Takeoff | 73.32% | 129.900M |
| Break the Bank | 77.38% | 259.201M |
| Clinical Precision | 74.61% | 79.146M |
| Stacking the Deck | 75.95% | 前置无自有奖励 |
| Ace in the Hole | 64.88% | 307.306M |
| Hostile Takeover | 59.94% | 450.401M |

这些 S0 是“全部空位由固定标尺成员填充”的反事实基线，不是历史平均阵容；不得拿它直接替代真实阵容回测。

---

## 5. DAG 与真实阵容复核

### 5.1 代码与流程事实

- `OcFlowEvaluator` 沿拓扑序传播概率质量，CHECK 多参与者取算术平均，FAIL 也可以到 GOOD_END。
- `OcFlowBacktestTest` 会对岗位编码做空白/非字母数字归一化；`CatBurglar#1` 与 `Cat Burglar#1` 可以正确匹配。
- 之前临时脚本漏掉归一化，导致 CP/StD 的相关 CHECK 错用 0.6 兜底；该“显著图错误”属于脚本误报。
- 原始配置写法与生产装配的归一化责任仍需在接入前处理；本轮没有写库修数，也没有修改 Java。

### 5.2 全网真实阵容回放

口径：9 个帮派、每期实际岗位成功率、参与者归一化、所有参与者必须存在；只读 SQL + 与 Java 同语义的 DAG 脚本。

| OC | 期数 | 实测成功率 | DAG 预测 | 误差 | z |
|---|---:|---:|---:|---:|---:|
| Blast from the Past | 2802 | 80.37% | 78.85% | −1.52 | 1.97 |
| Window of Opportunity | 1174 | 79.64% | 80.86% | +1.22 | −1.06 |
| Cleared for Takeoff | 206 | 82.52% | 81.78% | −0.75 | 0.28 |
| Break the Bank | 2081 | 77.22% | 76.65% | −0.57 | 0.62 |
| Clinical Precision | 2028 | 76.18% | 76.42% | +0.24 | −0.25 |
| Stacking the Deck | 98 | 79.59% | 80.41% | +0.82 | −0.20 |
| Ace in the Hole | 78 | 70.51% | 71.26% | +0.74 | −0.14 |
| Hostile Takeover | 39 | 74.36% | 71.87% | −2.49 | 0.35 |

8 支误差均在 ±2.5 点内；Ace 阻塞解除。Hostile 样本仍少，只观察、不调图。

### 5.3 Java 门禁执行结果

使用非默认 JDK21 显式指定 `JAVA_HOME` 后执行：

```powershell
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
mvn -o "-Dtest=OcFlowBacktestTest" "-Doc.flow.backtest.enabled=true" "-DfailIfNoTests=false" test
```

2026-10-27 实测 **BUILD SUCCESS，1 个测试、0 失败、0 错误**：

- 13 张图全部装配成功；8686 个历史 OC，参与者缺失为 0。
- 7/8 级门禁样本 8554 个：DAG Brier 0.16691，等级阶梯 0.16920，ΔBrier **−0.00229**（门禁 ≤ +0.002）。
- 校准平均分档偏差 **1.00 点**（门禁 ≤5），最差档 **2.71 点**（门禁 ≤7）。
- 低/中/高预测档实际成功率 72.47% / 78.99% / 83.70%，保持单调。
- 明细：`target/oc-flow-backtest-20261027-151106.txt`。

**Java 真实回测门禁已通过。** 本机的 `java` 命令虽为 21，但 Maven 默认仍使用 `JAVA_HOME=jdk-17`；后续所有 Maven 验证都要像上面一样显式引用 JDK21。

v0.7 实施后又完成两项真实只读验证：

1. `OcFlowMarginServiceTest`：通用岗位表 + faction 0 无覆盖场景，3359579 共 33 个候选；BTB `Thief#2` = 1.599802M、CP `Imitator#1` = 2.301513M，StD 链值与 Hostile ΔV 均与脚本一致。验证覆盖 DO→Graph 奖励读取、参与者归一化和链值。
2. `OcRecommendReplayTest`：6 个帮派、50 条 Top-3 推荐重复执行可复现，停转命中 3 次；真实分配 11 次且同一空位不重复；1 名成员（2095/3999793）因 23 个空位全部不满足严格成功率门槛而返回空，按 C-D7 单独统计，不再被旧回放误判为异常。

**帮派覆盖说明：** 20465 对 r9/StD 有更高门槛覆盖。三名用户的 42 岗模拟使用通用岗位表；生产继续使用既有 `findSlotRequirement` 的帮派覆盖，不绕过运营配置，因此实际候选数和数值可以不同。

---

## 6. 三名用户的准入与锚点

| 用户 | 可填岗位 / 42 | 核心胜任锚点 | v0.8全空场景首选 | 新顺序依据 |
|---|---:|---|---|---|
| xxxzzz [3359579] | 33 | r8核心，tier 9 | CP r8 `Imitator#1` | 同新队时间、同r8核心，ΔV 2.302M > BTB `Thief#2` 1.600M |
| Ciallo [2554043] | 42 | r9核心，tier 10 | Hostile r9 `Muscle#1` | 同ocId内ΔV 43.331M > `Negotiator#1` 37.033M |
| pakeh [3973672] | 8 | 无核心胜任，r7非负岗位兜底 | WoO r7 `Looter#1` | 同时间同r7大众，ΔV 0.372M > BftP `Picklock#1` 0 |

3359579 的 9 个未准入岗位：Ace 五岗（59/63/59/58/58）及 Hostile `Cat Burglar#1` 63、`Engineer#1` 60、`Muscle#1` 58、`Negotiator#1` 64，均未达到各自门槛。

3973672 只能填 8 个 r7 岗位；r8/r9 全部因实测成功率不足而被严格准入拦截。

---

## 7. v0.7历史完整试算（已被v0.8时间规则取代）

以下表格保留旧方案证据，不再代表当前首选。`队级` 为链级单位人天产出（M/人天）；`ΔV` 为每期边际期望收益（M），仅作诊断。v0.8当前结果以第6章及 `OcOriginalUserReplayTest` 回放为准。

### 7.1 xxxzzz [3359579]：33 条

| # | OC / 岗位 | 档位 | 能力/门槛/标尺 | 队级 | ΔV | 分组 |
|---:|---|---|---|---:|---:|---|
| 1 | BTB r8 Thief#2 | 核心 | 71/65/70 | 7.200 | +1.600 | 主推荐 |
| 2 | BTB r8 Robber#1 | 核心 | 70/65/70 | 7.200 | 0.000 | 主推荐 |
| 3 | StD r8 Imitator#1 | 核心 | 70/65/70 | 4.322 | 0.000 | 主推荐 |
| 4 | CP r8 Imitator#1 | 核心 | 73/65/70 | 3.298 | +2.302 | 主推荐 |
| 5 | BTB r8 Thief#1 | 大众 | 71/60/70 | 7.200 | +0.458 | 主推荐 |
| 6 | StD r8 Cat Burglar#1 | 大众 | 72/60/70 | 4.322 | +2.910 | 主推荐 |
| 7 | StD r8 Hacker#1 | 大众 | 72/60/70 | 4.322 | +2.626 | 主推荐 |
| 8 | StD r8 Driver#1 | 大众 | 68/55/65 | 4.322 | +0.519 | 主推荐 |
| 9 | CP r8 Cat Burglar#1 | 大众 | 75/60/70 | 3.298 | +1.943 | 主推荐 |
| 10 | CP r8 Cleaner#1 | 大众 | 73/60/70 | 3.298 | +1.741 | 主推荐 |
| 11 | CP r8 Assassin#1 | 大众 | 73/60/70 | 3.298 | +1.291 | 主推荐 |
| 12 | CFT r7 Interrogator#1 | 核心 | 81/65/70 | 3.608 | +10.130 | 主推荐 |
| 13 | CFT r7 Imitator#1 | 核心 | 79/65/70 | 3.608 | +8.777 | 主推荐 |
| 14 | CFT r7 Assassin#1 | 核心 | 79/65/70 | 3.608 | +5.795 | 主推荐 |
| 15 | BftP r7 Muscle#1 | 核心 | 81/65/70 | 2.860 | +9.628 | 主推荐 |
| 16 | BftP r7 Bomber#1 | 核心 | 84/65/70 | 2.860 | +9.146 | 主推荐 |
| 17 | BftP r7 Engineer#1 | 核心 | 82/65/70 | 2.860 | +7.526 | 主推荐 |
| 18 | WoO r7 Muscle#1 | 核心 | 84/65/70 | 2.055 | +6.295 | 主推荐 |
| 19 | WoO r7 Looter#2 | 核心 | 86/65/70 | 2.055 | +5.407 | 主推荐 |
| 20 | WoO r7 Muscle#2 | 核心 | 84/65/70 | 2.055 | +4.736 | 主推荐 |
| 21 | CFT r7 Pickpocket#1 | 大众 | 81/55/65 | 3.608 | +9.361 | 主推荐 |
| 22 | CFT r7 Techie#1 | 大众 | 81/55/65 | 3.608 | +9.202 | 主推荐 |
| 23 | CFT r7 Lookout#1 | 大众 | 80/55/65 | 3.608 | +4.459 | 主推荐 |
| 24 | BftP r7 Hacker#1 | 大众 | 83/55/65 | 2.860 | +6.817 | 主推荐 |
| 25 | BftP r7 Picklock#1 | 大众 | 84/55/65 | 2.860 | +6.503 | 主推荐 |
| 26 | BftP r7 Picklock#2 | 大众 | 84/55/65 | 2.860 | +4.843 | 主推荐 |
| 27 | WoO r7 Looter#1 | 大众 | 86/55/65 | 2.055 | +6.258 | 主推荐 |
| 28 | WoO r7 Engineer#1 | 大众 | 85/60/70 | 2.055 | +3.506 | 主推荐 |
| 29 | BTB r8 Muscle#1 | 核心 | 65/65/70 | 7.200 | −4.769 | 后置 |
| 30 | BTB r8 Muscle#3 | 核心 | 65/65/70 | 7.200 | −8.656 | 后置 |
| 31 | BTB r8 Muscle#2 | 大众 | 65/60/70 | 7.200 | −3.220 | 后置 |
| 32 | Hostile r9 Hacker#1 | 大众 | 63/60/60 | 5.097 | +7.881 | 高等级后置 |
| 33 | Hostile r9 Kidnapper#1 | 大众 | 60/60/60 | 5.097 | 0.000 | 高等级后置 |

关键解释：Hostile 两个大众岗虽然 ΔV 非负，但他在 r9 没有非负核心岗，因此锚点只能是 r8；这正是“不能只凭大众岗把普通中生代推上 9 级”。

### 7.2 Ciallo [2554043]：42 条

| # | OC / 岗位 | 档位 | 能力/门槛/标尺 | 队级 | ΔV |
|---:|---|---|---|---:|---:|
| 1 | Hostile r9 Negotiator#1 | 核心 | 75/65/65 | 5.097 | +37.033 |
| 2 | Hostile r9 Engineer#1 | 核心 | 74/65/65 | 5.097 | +36.291 |
| 3 | Hostile r9 Cat Burglar#1 | 核心 | 76/65/65 | 5.097 | +31.725 |
| 4 | Ace r9 Hacker#1 | 核心 | 74/65/65 | 4.322 | +29.805 |
| 5 | Ace r9 Imitator#1 | 核心 | 75/65/65 | 4.322 | +28.043 |
| 6 | Ace r9 Muscle#2 | 核心 | 76/65/65 | 4.322 | +19.501 |
| 7 | Hostile r9 Muscle#1 | 大众 | 75/60/60 | 5.097 | +43.331 |
| 8 | Hostile r9 Hacker#1 | 大众 | 74/60/60 | 5.097 | +30.487 |
| 9 | Hostile r9 Kidnapper#1 | 大众 | 74/60/60 | 5.097 | +25.533 |
| 10 | Ace r9 Muscle#1 | 大众 | 76/60/60 | 4.322 | +23.611 |
| 11 | Ace r9 Driver#1 | 大众 | 76/60/60 | 4.322 | +15.470 |
| 12 | BTB r8 Thief#2 | 核心 | 82/65/70 | 7.200 | +17.410 |
| 13 | BTB r8 Muscle#3 | 核心 | 81/65/70 | 7.200 | +17.021 |
| 14 | BTB r8 Robber#1 | 核心 | 81/65/70 | 7.200 | +13.844 |
| 15 | BTB r8 Muscle#1 | 核心 | 81/65/70 | 7.200 | +10.930 |
| 16 | StD r8 Imitator#1 | 核心 | 83/65/70 | 4.322 | +26.940 |
| 17 | CP r8 Imitator#1 | 核心 | 85/65/70 | 3.298 | +10.611 |
| 18 | BTB r8 Muscle#2 | 大众 | 81/60/70 | 7.200 | +6.572 |
| 19 | BTB r8 Thief#1 | 大众 | 82/60/70 | 7.200 | +5.093 |
| 20 | StD r8 Cat Burglar#1 | 大众 | 84/60/70 | 4.322 | +18.439 |
| 21 | StD r8 Hacker#1 | 大众 | 83/60/70 | 4.322 | +16.623 |
| 22 | StD r8 Driver#1 | 大众 | 83/55/65 | 4.322 | +2.416 |
| 23 | CP r8 Cleaner#1 | 大众 | 86/60/70 | 3.298 | +8.745 |
| 24 | CP r8 Cat Burglar#1 | 大众 | 86/60/70 | 3.298 | +5.819 |
| 25 | CP r8 Assassin#1 | 大众 | 85/60/70 | 3.298 | +5.467 |
| 26 | CFT r7 Imitator#1 | 核心 | 87/65/70 | 3.608 | +16.174 |
| 27 | CFT r7 Interrogator#1 | 核心 | 88/65/70 | 3.608 | +15.981 |
| 28 | CFT r7 Assassin#1 | 核心 | 87/65/70 | 3.608 | +10.457 |
| 29 | BftP r7 Muscle#1 | 核心 | 88/65/70 | 2.860 | +14.488 |
| 30 | BftP r7 Bomber#1 | 核心 | 89/65/70 | 2.860 | +11.990 |
| 31 | BftP r7 Engineer#1 | 核心 | 88/65/70 | 2.860 | +10.741 |
| 32 | WoO r7 Muscle#1 | 核心 | 89/65/70 | 2.055 | +8.399 |
| 33 | WoO r7 Looter#2 | 核心 | 90/65/70 | 2.055 | +6.586 |
| 34 | WoO r7 Muscle#2 | 核心 | 89/65/70 | 2.055 | +6.280 |
| 35 | CFT r7 Pickpocket#1 | 大众 | 88/55/65 | 3.608 | +12.922 |
| 36 | CFT r7 Techie#1 | 大众 | 87/55/65 | 3.608 | +12.439 |
| 37 | CFT r7 Lookout#1 | 大众 | 88/55/65 | 3.608 | +6.587 |
| 38 | BftP r7 Hacker#1 | 大众 | 88/55/65 | 2.860 | +8.763 |
| 39 | BftP r7 Picklock#1 | 大众 | 89/55/65 | 2.860 | +7.786 |
| 40 | BftP r7 Picklock#2 | 大众 | 89/55/65 | 2.860 | +6.014 |
| 41 | WoO r7 Looter#1 | 大众 | 90/55/65 | 2.055 | +7.115 |
| 42 | WoO r7 Engineer#1 | 大众 | 89/60/70 | 2.055 | +4.131 |

42 个候选全部属于主推荐区，没有后置项。

### 7.3 pakeh [3973672]：8 条

| # | OC / 岗位 | 档位 | 能力/门槛/标尺 | 队级 | ΔV | 分组 |
|---:|---|---|---|---:|---:|---|
| 1 | BftP r7 Picklock#1 | 大众 | 65/55/65 | 2.860 | 0.000 | 主推荐 |
| 2 | BftP r7 Picklock#2 | 大众 | 65/55/65 | 2.860 | 0.000 | 主推荐 |
| 3 | WoO r7 Looter#1 | 大众 | 66/55/65 | 2.055 | +0.372 | 主推荐 |
| 4 | WoO r7 Looter#2 | 核心 | 66/65/70 | 2.055 | −1.519 | 后置 |
| 5 | CFT r7 Techie#1 | 大众 | 59/55/65 | 3.608 | −3.642 | 后置 |
| 6 | CFT r7 Pickpocket#1 | 大众 | 59/55/65 | 3.608 | −3.981 | 后置 |
| 7 | BftP r7 Hacker#1 | 大众 | 62/55/65 | 2.860 | −1.108 | 后置 |
| 8 | WoO r7 Engineer#1 | 大众 | 61/60/70 | 2.055 | −3.313 | 后置 |

`Picklock#1/#2` 同为 0，按确定性顺序输出；负 ΔV 的 `Looter#2` 不再压在非负大众岗之前。

---

## 8. 已撤销的错误口径

| 撤销项 | 原因 |
|---|---|
| 按 `slot_short_code` 合并历史填充标尺 | 同短码不同坑位在 DAG 中重要性不同；合并会抹掉 CHECK、路径和敏感度差异 |
| 用 `Thief#2 = 73` 等历史填充中位当当前标尺 | 历史填充分工不是本轮反事实替补定义；用户已重新明确固定门槛偏移规则 |
| 只下调 BTB、却继续让 CP 使用 74 等历史标尺 | 标尺必须同口径覆盖全部 7/8/9 级目标岗位，不能逐队挑参数 |
| 纯 ΔV 跨 OC 直接排序 | 已实证倒向低门槛/大众岗；ΔV 金额只用于同 OC 内选坑 |
| `V0 × (1 + ΔV/V0)` | 展开为 `V0 + ΔV`，队值重复计算 |
| 负 ΔV 直接整级沉底，或核心岗无条件压过非负大众岗 | 前者会埋掉合理的 8 级核心，后者会让 pakeh 的 −1.519M 核心岗压在非负大众岗前 |
| 用平均奖励乘 ΔS 代替分结局收益 | 当前奖励已经落在 GOOD_END，应直接计算结局概率加权价值 |
| CP/StD 图存在显著结构错误 | 临时脚本未归一化参与者编码；修正脚本后误差为 +0.24/+0.82，不成立 |

---

## 9. 实施结果（v0.7）

### 9.1 配置与数据

已补 `reward_value` 的幂等 DDL；固定标尺由现有 `torn_setting_oc_slot` 推导，**没有新增 `torn_setting_oc_flow_substitute` 表**。生产已手工加列，使用 `ADD COLUMN IF NOT EXISTS`，不会发版启动时报列已存在。

另补 `add_lock_hostile_chain_if_missing`：仓内原初始化漏掉 `Lock Stock → Hostile Takeover`。迁移使用标量子查询取下一 ID，外层 `NOT EXISTS` 防重；真实库已有链时只读 SELECT 验证返回 0 行，缺失时才返回一行，避免 PostgreSQL 聚合空集仍返回一行导致重复插入。

两个修改后的 YAML 均已通过解析校验；未直接执行数据库写操作。

### 9.2 代码接线

1. `TornSettingOcFlowNodeDO` / `OcFlowNode` / `TornSettingOcFlowManager` 承载 `rewardValue`。
2. `OcFlowValuator` 复用 `OcFlowEvaluator` 的结局分布计算分结局价值，不重写 DAG；货币计算使用 BigDecimal。
3. `OcFlowSlotCodes` 统一参与者归一化；`OcFlowSubstitutePolicy` 实现逐坑固定标尺，r10 未定义时回退。
4. `OcFlowMarginService` 构造真实成员 + 空位标尺 + 本次已分配成员的基准队伍，计算每候选 V0/V1 与链式 ΔV；缺图、缺奖励、缺链值返回 null。
5. `OcRecommendCandidate` 承载可空 `marginalValue`，严格准入仍只走 `OcSlotEligibility`。
6. `OcRecommendRanker` 实现锚点分组 + R6 跨 OC + 同 OC ΔV；baseline 与最终排序共用业务键。
7. 推荐与分配两个 Service 只负责装配全岗位和调用统一边际服务；分配后岗位成功率进入下一个人的基准队伍。
8. `OcRecommendRating` 合成与完整顺序单调不减的展示分；不改徽章金额禁令。
9. 未改巡检、OC新队规划器和分钱系数表。

### 9.3 验证结果

- 生产编译通过；全量测试 **1358 个通过、0 失败、0 错误、9 个跳过**。
- 60 个聚焦测试通过：固定标尺、分结局价值、链值、锚点分组、负ΔV后置、缺数据回退、同OC不去重、展示分、推荐/分配与指令层。
- `OcFlowBacktestTest`：真实回测门禁通过。
- `OcFlowMarginServiceTest`：33 个真实用户候选与脚本数值一致。
- `OcRecommendReplayTest`：6 帮、50 条推荐可复现，停转命中 3 次；真实分配 11 次且同一空位不重复；严格准入空结果 1 人。
- `git diff --check` 通过；未提交、待技术专家 Review。

### 9.4 v0.8 真实时间排序实施与验证

1. `OcRecommendRanker` 使用有效层级锚点、真实readyTime、核心8小时容差、新队2.5小时、同时间ΔV与同ocId选坑；R6仅保留诊断。成对规则使用稳定选择排序，避免条件比较器传递性风险。
2. `OcRecommendRating` 按业务优先级生成展示分，并列候选同分。
3. `TornOcAssignService` 用OC副本把已推进24小时交给下一个人的排序，并逐人递减剩余空位；共享DO仍不改写。
4. `OcRecommendRankerTest` 固化全部控制变量场景；`OcKingdeeReplayTest` 用加入前真实阵容验证Ship `Hustler#1`首选；`OcOriginalUserReplayTest` 记录原三用户的新首选。
5. 全量测试 **1371个通过、0失败、0错误、12个跳过**；真实推荐回放6帮54条可复现、真实分配12次，最大单次88ms。
6. `OcFlowBacktestTest` 与 `OcFlowMarginServiceTest` 均通过；未执行数据库写操作，未改巡检、OC新队规划器和分钱系数表。

### 9.5 v0.9 大锅饭候选分层实施与验证

1. `TornOcRecommendService` / `TornOcAssignService` 在严格成功率准入后、DAG计算前调用 `getRotationOcNames`；有可填大锅饭候选时只保留这些候选，无候选才下探。
2. 推荐存在大锅饭候选且baseline为非大锅饭时清除baseline；当前大锅饭及下探场景仍保留baseline。已跑进度的当前队仍只允许队内换岗。
3. 48个聚焦测试通过；全量测试 **1376个通过、0失败、0错误、12个跳过**。
4. shimri真实只读生产入口回放Top-3转为WoO `Muscle#1`、WoO `Muscle#2`、BftP `Bomber#1`，已停转3级队不再出现。
5. 6帮真实回放53条推荐可复现、12次有效分配且空位不重复，最大单次81ms；本轮所有推荐均命中大锅饭候选，未出现下探结果。
6. 未执行数据库写操作，未改DAG、真实时间排序、巡检、OC新队规划器和分钱系数表。

### 9.6 v0.10 同队真实换岗实施与验证

1. `TornOcRecommendService` 在存在同队候选时复制baseline槽位并清空 `userId/passRate`，保持现岗与移动候选相对同一标尺基准计算ΔV；共享DO不被改写，跨队与分配不进入该分支。
2. `OcRecommendRanker` 先判断是否存在严格更优同队候选：当前最佳/并列则全部过滤，存在则更优岗位排前、其余备选保留。同ocId仍只按ΔV选坑，不比较readyTime。
3. 同队理由由 `buildPositionChangeReason` 输出“队内换岗”，徽章为INFO；跨队真实等待文案不变。
4. 56个聚焦测试通过；全量测试 **1378项、0失败、0错误、12个跳过**。
5. Simon当前Thief#2的真实生产入口回放返回空且 `currentScore` 非空，指令层可恢复“当前加入岗位已是最佳选择”，不再推荐回Muscle#3。6帮53条推荐与12次分配回放通过，最大单次109ms。
6. 未执行数据库写操作，未改跨队readyTime排序、DAG图、巡检、OC新队规划器和分钱系数表。

### 9.7 v0.11 核心标记与推荐标尺解耦实施与验证

1. 新增幂等 Liquibase 迁移 `1.9.7/oc-slot-benchmark.yaml`（并在 master 注册）：`torn_setting_oc_slot` 增加 `is_core`（BOOLEAN NOT NULL DEFAULT FALSE）与 `benchmark_pass_rate`（INTEGER），按整 5 分档精确初始化 7/8/9/10 级全部 67 个岗位（r7 核70/众65、WoO Engineer#1 70；r8 核70/众70、StD Driver#1 65；r9 核70/众65；r10 核65/众60）。
2. `TornSettingOcSlotDO` 增加 `isCore`、`benchmarkPassRate`，`overridePassRate` 仅覆盖准入门槛并原样保留二者；`TornSettingOcSlotMapper.xml` 与 `TornSettingOcSyncManager` 同步默认值（非核心、无标尺）。
3. `OcFlowSubstitutePolicy` 改读显式 `benchmarkPassRate`（null 或越界返回 null）；`OcRecommendRanker` 严格读显式 `isCore`，并在 `MAIN_GROUP` 同 OC 内先核心后大众、`NEGATIVE_GROUP`（及 `ABOVE_ANCHOR_GROUP`）同/跨 OC 均大众优先于核心且禁用跨 OC 核心 8 小时容差。
4. 聚焦单元测试 69/69 通过（含新增核心/大众/负边际/解耦/覆盖保留用例）；PN (`20465`)、NOV (`16335`)、BSU (`11796`) 全员 279 人只读 A/B 回放验证通过；未直接执行数据库写操作，待 Liquibase 迁移落库后可执行库依赖回放。

---

## 10. 保留边界

1. Ship Happens 的5个GOOD_END已于2026-10-28灌入230/160/130/130/100M并验证可算；Crane Reaction 的结局奖励未灌，Manifest Cruelty → Gone Fission → Crane 因终端缺奖励整链ΔV=null，不伪造边际。
2. r10 的固定 DAG 标尺未定义，当前ΔV=null，不套用r9；缺数据候选只按时间/层级/空位推荐，不回退R6。
3. 成员能力会涨。真实用户完整顺序属于当前快照，集成验证只在显式开关下运行，不硬编码为普通 CI 的永久顺序断言。
4. 通用岗位表与帮派门槛覆盖是两种场景；生产保留覆盖，模拟对比时必须明确使用哪一种。

## 11. 停止条件

- 为迎合某个用户而单独调整某支 OC 的标尺；标尺必须全目标岗位同规则。
- 再按短码合并坑位，或把 priority 额外叠入核心/大众分层。
- 全池直接按ΔV金额排序，或重复计算队值；ΔV只允许在已确认的同时间同层级场景跨OC决胜及同ocId选坑。
- 为得到预期顺序而删除负 ΔV、无记录或门槛不足候选的真实信息。
- 缺图/缺奖励/缺链值按合法 ΔV=0 处理；缺失必须是 null 并回退。
- 数据/图校验未通过时，不靠调参掩盖。
