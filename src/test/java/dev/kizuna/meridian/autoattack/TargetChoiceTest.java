package dev.kizuna.meridian.autoattack;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Optional;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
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

    @Test
    public void pointBlankBodyCountsAsAimed() {
        // 实机存档里的一组坐标：尸壳贴在面前、高出一格，准星从它左边擦过。身体中心偏了三十多度，人其实就在准星旁边。
        Vec3 eye = new Vec3(0.185, 65.62, 1.552);
        Vec3 forward = new Vec3(0, 0, 1);
        AABB husk = body(0.5, 65, 2.3);
        Vec3 center = husk.getCenter().subtract(eye).normalize();
        assertTrue(Math.toDegrees(Math.acos(center.dot(forward))) > REACH.maxAngleDegrees());
        assertTrue(TargetChoice.offCrosshairDegrees(eye, forward, husk) < 2);
    }

    @Test
    public void angleIsMeasuredToTheNearestPartOfTheBody() {
        // 压在身上是 0；相机在身体里也是 0；正侧面、身后照常量出大角度。
        Vec3 eye = new Vec3(0, 1.6, 0);
        Vec3 forward = new Vec3(0, 0, 1);
        assertEquals(0, TargetChoice.offCrosshairDegrees(eye, forward, body(0, 0, 5)), 1.0E-6);
        assertEquals(0, TargetChoice.offCrosshairDegrees(eye, forward, body(0, 0, 0)), 1.0E-6);
        assertEquals(Math.toDegrees(Math.atan2(4.7, 5)),
                TargetChoice.offCrosshairDegrees(eye, forward, body(5, 0, 5)), 1.0E-6);
        assertEquals(90, TargetChoice.offCrosshairDegrees(eye, forward, body(5, 0, 0)), 1.0E-6);
        assertTrue(TargetChoice.offCrosshairDegrees(eye, forward, body(0, 0, -5)) > 170);
    }

    private static AABB body(double x, double y, double z) {
        // 站在这一点上的人形身体：宽 0.6、高 1.95。
        return new AABB(x - 0.3, y, z - 0.3, x + 0.3, y + 1.95, z + 0.3);
    }
}
