package dev.kizuna.meridian.autoattack;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * 自动攻击选目标的纯规则（用户定）：玩家自己锁定的目标优先；否则在准星一定角度、一定距离内按三档挑——
 * 先敌对生物，没有再其他生物，最后玩家；同一档里挑最近的，一样近挑离准星近的。哪些候选算哪一档、哪些先排除由调用方判断。
 */
public final class TargetChoice {
    public enum Tier { HOSTILE, CREATURE, PLAYER }

    /** 一个候选：angleDegrees 是它偏离准星的角度（量到身体上离准星最近的一点），distance 是到玩家的距离（格）。 */
    public record Candidate<T>(T target, Tier tier, double angleDegrees, double distance) { }

    /** 角度和距离的上限。 */
    public record Reach(double maxAngleDegrees, double maxDistance) {
        public static final Reach DEFAULT = new Reach(30, 16);

        public Reach {
            // 角度 (0, 90]，距离 (0, 64]。
            if (!(maxAngleDegrees > 0 && maxAngleDegrees <= 90 && maxDistance > 0 && maxDistance <= 64)) {
                throw new IllegalArgumentException("自动攻击选目标范围超出界限");
            }
        }
    }

    private TargetChoice() {
        // 只有静态规则。
    }

    /** 从 eye 沿 forward 看出去，准星偏离这个身体多少度：量到身体上离准星最近的一点，压在身上约等于 0。 */
    public static double offCrosshairDegrees(Vec3 eye, Vec3 forward, AABB body) {
        // 量身体中心的话，贴脸的敌人占满半边画面，中心也会偏出三十度，反而选不到。
        Vec3 ahead = forward.normalize();
        double depth = Math.max(0, body.getCenter().subtract(eye).dot(ahead));
        Vec3 sight = eye.add(ahead.scale(depth));
        Vec3 nearest = new Vec3(Math.clamp(sight.x, body.minX, body.maxX),
                Math.clamp(sight.y, body.minY, body.maxY), Math.clamp(sight.z, body.minZ, body.maxZ));
        Vec3 toBody = nearest.subtract(eye);
        double length = toBody.length();
        if (length == 0) {
            return 0;
        }
        return Math.toDegrees(Math.acos(Math.clamp(toBody.dot(ahead) / length, -1, 1)));
    }

    public static <T> Optional<T> choose(Optional<T> locked, List<Candidate<T>> candidates, Reach reach) {
        // 锁定的目标优先，不看档位和角度；其余按档、按距离、按角度挑第一个。
        if (locked.isPresent()) {
            return locked;
        }
        Comparator<Candidate<T>> order = Comparator.<Candidate<T>>comparingInt(candidate -> candidate.tier().ordinal())
                .thenComparingDouble(Candidate::distance)
                .thenComparingDouble(Candidate::angleDegrees);
        return candidates.stream()
                .filter(candidate -> candidate.angleDegrees() <= reach.maxAngleDegrees())
                .filter(candidate -> candidate.distance() <= reach.maxDistance())
                .min(order)
                .map(Candidate::target);
    }
}
