package dev.kizuna.meridian.autoattack;

import java.util.EnumSet;
import java.util.Set;

/**
 * 玩家自己的自动攻击设置，只存在客户端本地：哪几档生物可以被选成目标、没有能出的式时左键做什么。
 * 服务端照样按自己的规则再核一遍目标，这里只会让可选的目标变少。
 */
public record AutoAttackSettings(Set<TargetChoice.Tier> targets, WhenUnreachable whenUnreachable) {
    /** 没有目标、够不着或没有能出的式时：原版挥一下拳，或者什么也不做。 */
    public enum WhenUnreachable { SWING, NOTHING }

    /** 三档都选、够不着时挥拳。 */
    public static final AutoAttackSettings DEFAULT = new AutoAttackSettings(
            EnumSet.allOf(TargetChoice.Tier.class), WhenUnreachable.SWING);

    public AutoAttackSettings {
        // 不可变；一档都不选也可以，那就只打自己锁定的目标。
        targets = Set.copyOf(targets);
    }

    public boolean allows(TargetChoice.Tier tier) {
        // 这一档能不能自动选。
        return targets.contains(tier);
    }

    public AutoAttackSettings toggled(TargetChoice.Tier tier) {
        // 勾上或去掉一档。
        var next = EnumSet.noneOf(TargetChoice.Tier.class);
        next.addAll(targets);
        if (!next.remove(tier)) {
            next.add(tier);
        }
        return new AutoAttackSettings(next, whenUnreachable);
    }

    public AutoAttackSettings swingToggled() {
        // 换成另一种做法。
        var next = WhenUnreachable.SWING;
        if (whenUnreachable == WhenUnreachable.SWING) {
            next = WhenUnreachable.NOTHING;
        }
        return new AutoAttackSettings(targets, next);
    }
}
