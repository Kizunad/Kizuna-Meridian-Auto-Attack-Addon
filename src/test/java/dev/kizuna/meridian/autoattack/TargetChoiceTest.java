package dev.kizuna.meridian.autoattack;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.util.List;
import java.util.Optional;
import org.junit.Test;

/** 自动攻击选目标：锁定优先，三档次序，同档按距离再按角度，超出范围不算。 */
public final class TargetChoiceTest {
    private static final TargetChoice.Reach REACH = TargetChoice.Reach.DEFAULT;

    private static TargetChoice.Candidate<String> candidate(String name, TargetChoice.Tier tier, double angle,
                                                            double distance) {
        // 测试里用名字代替实体。
        return new TargetChoice.Candidate<>(name, tier, angle, distance);
    }

    @Test
    public void lockedTargetWinsOverEverything() {
        // 锁定的目标哪怕不在准星附近也选它。
        var candidates = List.of(candidate("僵尸", TargetChoice.Tier.HOSTILE, 1, 2));
        assertEquals(Optional.of("锁定"), TargetChoice.choose(Optional.of("锁定"), candidates, REACH));
    }

    @Test
    public void hostileBeforeCreatureBeforePlayer() {
        // 档位先于距离：远一些的敌对生物也比近处的猪、玩家先。
        var candidates = List.of(
                candidate("玩家", TargetChoice.Tier.PLAYER, 0, 1),
                candidate("猪", TargetChoice.Tier.CREATURE, 0, 2),
                candidate("骷髅", TargetChoice.Tier.HOSTILE, 20, 12));
        assertEquals(Optional.of("骷髅"), TargetChoice.choose(Optional.empty(), candidates, REACH));
        var noHostile = List.of(candidates.get(0), candidates.get(1));
        assertEquals(Optional.of("猪"), TargetChoice.choose(Optional.empty(), noHostile, REACH));
        assertEquals(Optional.of("玩家"), TargetChoice.choose(Optional.empty(), List.of(candidates.get(0)), REACH));
    }

    @Test
    public void sameTierNearestThenClosestToCrosshair() {
        // 同一档挑近的；一样近挑离准星近的。
        var candidates = List.of(
                candidate("远", TargetChoice.Tier.HOSTILE, 0, 9),
                candidate("近但偏", TargetChoice.Tier.HOSTILE, 25, 4),
                candidate("近且正", TargetChoice.Tier.HOSTILE, 5, 4));
        assertEquals(Optional.of("近且正"), TargetChoice.choose(Optional.empty(), candidates, REACH));
    }

    @Test
    public void outsideAngleOrDistanceIsIgnored() {
        // 角度超出 30°、距离超出 16 格的都不算；全不算就没有目标（客户端只挥拳）。
        var candidates = List.of(
                candidate("身后", TargetChoice.Tier.HOSTILE, 120, 2),
                candidate("太远", TargetChoice.Tier.HOSTILE, 0, 17));
        assertEquals(Optional.empty(), TargetChoice.choose(Optional.empty(), candidates, REACH));
    }

    @Test
    public void reachRejectsOutOfBounds() {
        // 范围配置越界直接拒绝。
        assertThrows(IllegalArgumentException.class, () -> new TargetChoice.Reach(0, 16));
        assertThrows(IllegalArgumentException.class, () -> new TargetChoice.Reach(30, 65));
    }
}
