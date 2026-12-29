package pn.torn.goldeneye.torn.service.faction.oc.planning.search;

import pn.torn.goldeneye.torn.model.faction.crime.planning.OcPlanSlot;
import pn.torn.goldeneye.torn.model.faction.crime.planning.OcRefreshSafetyRequest;
import pn.torn.goldeneye.torn.model.faction.crime.planning.OcRefreshVector;
import pn.torn.goldeneye.torn.model.faction.crime.planning.OcTeamDemand;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 刷新向量代表最坏组合规划器。单普通池取全部纯单模板角点加一个稀缺优先轮询混配探针；
 * 单高阶池取全部纯链角点，链数不少于2次时加一个均分混配探针；两池均正时只取
 * 纯普通角点与纯高阶角点的交叉。模板按岗位人数、门槛、等级从难到易稳定排序，
 * 供评估器最先探测最困难组合并尽快失败。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.08.15
 */
final class OcRefreshCombinationPlanner {

    /**
     * 生成向量的确定性代表最坏组合列表。
     *
     * @param request 求解请求
     * @param vector  待评估刷新向量
     * @return 代表组合列表；缺失模板配置时返回空列表
     */
    List<Combination> combinations(OcRefreshSafetyRequest request, OcRefreshVector vector) {
        boolean normalOnly = vector.highCount() == 0;
        boolean highOnly = vector.normalCount() == 0;
        List<List<OcTeamDemand>> normalGroups = normalGroups(request);
        boolean normalMixedProbe = normalOnly && vector.normalCount() > 0;
        boolean highMixedProbe = highOnly && vector.highCount() >= 2;
        List<int[]> normalCombinations = distributions(normalGroups, vector.normalCount(),
                normalMixedProbe);
        List<int[]> highCombinations = distributions(request.highChains(), vector.highCount(),
                highMixedProbe);
        List<Combination> result = new ArrayList<>();
        for (int[] normal : normalCombinations) {
            for (int[] high : highCombinations) {
                result.add(new Combination(normal, high));
            }
        }
        return result;
    }

    /**
     * 将普通模板按时序包装为单节点模板组。
     *
     * @param request 求解请求
     * @return 普通模板组列表
     */
    private List<List<OcTeamDemand>> normalGroups(OcRefreshSafetyRequest request) {
        List<List<OcTeamDemand>> groups = new ArrayList<>();
        for (OcTeamDemand template : request.normalTemplates()) {
            groups.add(List.of(template));
        }
        return groups;
    }

    /**
     * 计算单个池的代表分配方案。
     *
     * @param groups            模板组列表
     * @param total             该池总刷新次数
     * @param includeMixedProbe 是否追加混配探针
     * @return 确定性分配方案列表
     */
    private List<int[]> distributions(List<List<OcTeamDemand>> groups, int total,
                                      boolean includeMixedProbe) {
        if (total == 0) {
            return List.of(new int[0]);
        }
        if (groups.isEmpty()) {
            return List.of();
        }
        List<Integer> order = difficultyOrder(groups);
        List<int[]> result = new ArrayList<>();
        for (int index : order) {
            int[] pureCorner = new int[groups.size()];
            pureCorner[index] = total;
            result.add(pureCorner);
        }
        if (includeMixedProbe) {
            int[] mixed = roundRobin(groups.size(), total, order);
            if (result.stream().noneMatch(item -> Arrays.equals(item, mixed))) {
                result.add(mixed);
            }
        }
        return result;
    }

    /**
     * 计算按难度从难到易排列的模板下标顺序。
     *
     * @param groups 模板组列表
     * @return 排序后的模板下标
     */
    private List<Integer> difficultyOrder(List<List<OcTeamDemand>> groups) {
        List<Integer> order = new ArrayList<>();
        for (int index = 0; index < groups.size(); index++) {
            order.add(index);
        }
        order.sort((left, right) -> compareDifficulty(groups.get(left), groups.get(right),
                left, right));
        return order;
    }

    /**
     * 从难到易比较两个模板组：岗位人数多、门槛高、等级高者更难。
     *
     * @param left       左模板组
     * @param right      右模板组
     * @param leftIndex  左模板下标
     * @param rightIndex 右模板下标
     * @return 左模板更难时返回负数
     */
    private int compareDifficulty(List<OcTeamDemand> left, List<OcTeamDemand> right,
                                  int leftIndex, int rightIndex) {
        Difficulty leftDifficulty = Difficulty.of(left);
        Difficulty rightDifficulty = Difficulty.of(right);
        int result = Integer.compare(rightDifficulty.totalSlots(), leftDifficulty.totalSlots());
        if (result != 0) {
            return result;
        }
        result = Integer.compare(rightDifficulty.maxRequiredPassRate(),
                leftDifficulty.maxRequiredPassRate());
        if (result != 0) {
            return result;
        }
        result = Integer.compare(rightDifficulty.maxRank(), leftDifficulty.maxRank());
        if (result != 0) {
            return result;
        }
        return Integer.compare(leftIndex, rightIndex);
    }

    /**
     * 按稀缺优先轮询分配总次数：排在越前的困难模板获得余数次数的概率越高。
     *
     * @param typeCount 模板数
     * @param total     总次数
     * @param order     按难度从难到易的模板下标
     * @return 轮询分配方案
     */
    private int[] roundRobin(int typeCount, int total, List<Integer> order) {
        int[] result = new int[typeCount];
        for (int count = 0; count < total; count++) {
            result[order.get(count % typeCount)]++;
        }
        return result;
    }

    /**
     * 模板组难度画像。
     *
     * @param totalSlots          完整岗位数
     * @param maxRequiredPassRate 最高岗位门槛
     * @param maxRank             最高等级
     */
    private record Difficulty(
            int totalSlots,
            int maxRequiredPassRate,
            int maxRank) {

        /**
         * 从模板组计算难度画像。
         *
         * @param demands 模板组中的岗位需求
         * @return 难度画像
         */
        private static Difficulty of(List<OcTeamDemand> demands) {
            int totalSlotCount = 0;
            int highestRequiredPassRate = 0;
            int highestRank = 0;
            for (OcTeamDemand demand : demands) {
                totalSlotCount += demand.slots().size();
                highestRank = Math.max(highestRank, demand.rank());
                for (OcPlanSlot slot : demand.slots()) {
                    highestRequiredPassRate = Math.max(highestRequiredPassRate, slot.requiredPassRate());
                }
            }
            return new Difficulty(totalSlotCount, highestRequiredPassRate, highestRank);
        }
    }

    /**
     * 普通池与高阶池的组合选择。
     *
     * @param normalCombination 普通池各模板出现次数
     * @param highCombination   高阶池各链出现次数
     */
    record Combination(
            int[] normalCombination,
            int[] highCombination) {

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof Combination(var thatNormalCombination, var thatHighCombination))) {
                return false;
            }
            return Arrays.equals(normalCombination, thatNormalCombination)
                    && Arrays.equals(highCombination, thatHighCombination);
        }

        @Override
        public int hashCode() {
            int result = Arrays.hashCode(normalCombination);
            result = 31 * result + Arrays.hashCode(highCombination);
            return result;
        }

        @Override
        public String toString() {
            return "Combination[normalCombination=" + Arrays.toString(normalCombination)
                    + ", highCombination=" + Arrays.toString(highCombination) + "]";
        }
    }
}
