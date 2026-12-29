package pn.torn.goldeneye.torn.service.faction.attack;

import com.baomidou.mybatisplus.extension.conditions.query.LambdaQueryChainWrapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import pn.torn.goldeneye.base.torn.TornApi;
import pn.torn.goldeneye.repository.dao.faction.attack.TornFactionAttackDAO;
import pn.torn.goldeneye.repository.model.faction.attack.TornFactionAttackDO;
import pn.torn.goldeneye.torn.model.faction.attack.TornFactionAttackModifierVO;
import pn.torn.goldeneye.torn.model.faction.attack.TornFactionAttackRespVO;
import pn.torn.goldeneye.torn.model.faction.attack.TornFactionAttackUserVO;
import pn.torn.goldeneye.torn.model.faction.attack.TornFactionAttackVO;
import pn.torn.goldeneye.torn.service.data.TornAttackLogService;
import pn.torn.goldeneye.torn.service.user.TornUserStateService;
import pn.torn.goldeneye.utils.JsonUtils;

import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

/**
 * 帮派攻击记录解析测试。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.08.21
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("帮派攻击记录解析测试")
class TornFactionAttackServiceTest {

    private static final long DEFENDER_ID = 1513571L;

    /**
     * 攻击响应报文模板, 顶层chain字段与Torn API v2返回结构一致
     */
    private static final String ATTACK_JSON_TEMPLATE = """
            {"attacks":[{"id":460004,"code":"3762529d","started":1767225600,"ended":1767225660,
            "attacker":{"id":4174070,"name":"ZerionDz0","faction":{"id":1000,"name":"Attacker Faction"}},
            "defender":{"id":1513571,"name":"rwDefender","faction":{"id":2000,"name":"Defender Faction"}},
            "result":"Attacked","respect_gain":1.5,"respect_loss":0.5,"chain": %s,
            "is_interrupted":false,"is_stealthed":false,"is_raid":false,"is_ranked_war":false,
            "modifiers":{"fair_fight":1.0,"war":1.0,"retaliation":1.0,"group":1.0,
            "overseas":1.0,"chain":1.0,"warlord":1.0}}]}""";

    @Mock
    private TornApi tornApi;

    @Mock
    private TornAttackLogService attackLogService;

    @Mock
    private TornUserStateService userStateService;

    @Mock
    private TornFactionAttackDAO attackDao;

    @Test
    @DisplayName("已有攻击记录仍收集非空attackLogId")
    void parseAttackList_existingAttack_collectsLogIdWithoutReSave() {
        long attackId = 460001L;
        stubExistingIds(List.of(buildExistingAttack(attackId)));
        TornFactionAttackRespVO resp = buildResp(buildAttack(attackId, "3762529d"));

        Set<String> logIdSet = new HashSet<>();
        Map<Long, String> userNameMap = new HashMap<>();
        List<TornFactionAttackDO> attackList = buildService().parseAttackList(
                LocalDateTime.now(), resp, Map.of(), logIdSet, userNameMap, Map.of());

        assertTrue(attackList.isEmpty(), "已存在攻击不得重复生成DO落库");
        assertEquals(Set.of("3762529d"), logIdSet, "已存在攻击的非空日志Code必须收集, 保证重叠重试可重抓");
        assertEquals("ZerionDz0", userNameMap.get(4174070L), "已存在攻击的攻方昵称必须恢复, 供日志重抓还原事实文本");
        assertEquals("GoodLuck", userNameMap.get(2356929L), "已存在攻击的守方昵称必须恢复, 供日志重抓还原事实文本");
    }

    @Test
    @DisplayName("空白attackLogId不收集")
    void parseAttackList_blankLogId_notCollected() {
        stubExistingIds(List.of());
        TornFactionAttackRespVO resp = buildResp(
                buildAttack(460002L, null), buildAttack(460003L, "   "));

        Set<String> logIdSet = new HashSet<>();
        Map<Long, String> userNameMap = new HashMap<>();
        List<TornFactionAttackDO> attackList = buildService().parseAttackList(
                LocalDateTime.now(), resp, Map.of(), logIdSet, userNameMap, Map.of());

        assertTrue(logIdSet.isEmpty(), "null或空白Code不得进入logIdSet");
        assertEquals(2, attackList.size(), "新攻击仍正常解析为DO");
        assertEquals("rwDefender", userNameMap.get(DEFENDER_ID), "新攻击的攻守昵称仍必须写入userNameMap");
    }

    @Test
    @DisplayName("chain为null时兜底为0")
    void parseAttackList_nullChain_fallbackToZero() {
        stubExistingIds(List.of());
        TornFactionAttackRespVO resp = JsonUtils.jsonToObj(ATTACK_JSON_TEMPLATE.formatted("null"),
                TornFactionAttackRespVO.class);

        List<TornFactionAttackDO> attackList = buildService().parseAttackList(LocalDateTime.now(), resp,
                Map.of(), new HashSet<>(), new HashMap<>(), Map.of());

        assertEquals(1, attackList.size(), "新攻击应解析为DO");
        assertEquals(0, attackList.getFirst().getChain(), "无chain时兜底为0, 避免写入NOT NULL的chain列失败");
    }

    @Test
    @DisplayName("chain为正整数时原样保留")
    void parseAttackList_positiveChain_preserved() {
        stubExistingIds(List.of());
        TornFactionAttackRespVO resp = JsonUtils.jsonToObj(ATTACK_JSON_TEMPLATE.formatted("25"),
                TornFactionAttackRespVO.class);

        List<TornFactionAttackDO> attackList = buildService().parseAttackList(LocalDateTime.now(), resp,
                Map.of(), new HashSet<>(), new HashMap<>(), Map.of());

        assertEquals(1, attackList.size(), "新攻击应解析为DO");
        assertEquals(25, attackList.getFirst().getChain(), "正整数chain应原样保留");
    }

    private TornFactionAttackService buildService() {
        return new TornFactionAttackService(tornApi, attackLogService, userStateService, attackDao);
    }

    private void stubExistingIds(List<TornFactionAttackDO> existingList) {
        LambdaQueryChainWrapper<TornFactionAttackDO> wrapper = mock(LambdaQueryChainWrapper.class);
        doReturn(wrapper).when(attackDao).lambdaQuery();
        doReturn(wrapper).when(wrapper).in(any(), anyCollection());
        doReturn(existingList).when(wrapper).list();
    }

    private TornFactionAttackDO buildExistingAttack(long attackId) {
        TornFactionAttackDO existing = new TornFactionAttackDO();
        existing.setId(attackId);
        existing.setAttackUserId(4174070L);
        existing.setAttackUserNickname("ZerionDz0");
        existing.setDefendUserId(2356929L);
        existing.setDefendUserNickname("GoodLuck");
        return existing;
    }

    private TornFactionAttackRespVO buildResp(TornFactionAttackVO... attacks) {
        TornFactionAttackRespVO resp = new TornFactionAttackRespVO();
        resp.setAttacks(List.of(attacks));
        return resp;
    }

    private TornFactionAttackVO buildAttack(long id, String code) {
        TornFactionAttackUserVO defender = new TornFactionAttackUserVO();
        defender.setId(DEFENDER_ID);
        defender.setName("rwDefender");

        TornFactionAttackVO attack = new TornFactionAttackVO();
        attack.setId(id);
        attack.setCode(code);
        attack.setDefender(defender);
        attack.setModifiers(new TornFactionAttackModifierVO());
        return attack;
    }
}
