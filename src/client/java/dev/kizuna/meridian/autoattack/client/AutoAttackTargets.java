package dev.kizuna.meridian.autoattack.client;

import dev.kizuna.meridian.autoattack.AutoAttackSettings;
import dev.kizuna.meridian.autoattack.TargetChoice;
import dev.kizuna.meridian.combat.fabric.client.CombatAim;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/**
 * 客户端选自动攻击的目标：锁定的优先；否则从准星附近、视线能到的生物里按「敌对 → 其他生物 → 玩家」挑最近的。
 * 其他生物先排除自己驯服的、自己骑着或载着自己的、盔甲架；玩家那一档只在服务器开着 PvP 时有；
 * 玩家在设置里没勾的档不选，自己锁定的不受勾选影响。服务端还会再核一遍。
 */
final class AutoAttackTargets {
    private static final double DEGREES_PER_RADIAN = 180 / Math.PI;

    private AutoAttackTargets() {
        // 只有静态规则。
    }

    static Optional<LivingEntity> choose(Minecraft client, TargetChoice.Reach reach, boolean pvp,
                                         AutoAttackSettings settings) {
        // 准星方向取实际渲染相机（越肩时是画面中心），距离从人物算。
        LocalPlayer player = client.player;
        Optional<LivingEntity> locked = CombatAim.locked()
                .filter(entity -> entity instanceof LivingEntity living && living.isAlive())
                .map(LivingEntity.class::cast);
        var camera = client.gameRenderer.mainCamera();
        Vec3 eye = camera.position();
        Vec3 forward = new Vec3(camera.forwardVector());
        var candidates = new ArrayList<TargetChoice.Candidate<LivingEntity>>();
        var area = player.getBoundingBox().inflate(reach.maxDistance());
        for (Entity entity : client.level.getEntities(player, area, entity -> entity instanceof LivingEntity)) {
            var living = (LivingEntity) entity;
            Optional<TargetChoice.Tier> tier = tier(player, living, pvp);
            if (tier.isEmpty() || !settings.allows(tier.get()) || !living.isAlive() || living.isSpectator() || !player.hasLineOfSight(living)) {
                continue;
            }
            Vec3 toTarget = living.getBoundingBox().getCenter().subtract(eye);
            double angle = angleDegrees(forward, toTarget);
            candidates.add(new TargetChoice.Candidate<>(living, tier.get(), angle, player.distanceTo(living)));
        }
        return TargetChoice.choose(locked, List.copyOf(candidates), reach);
    }

    static Optional<TargetChoice.Tier> tier(LocalPlayer player, LivingEntity entity, boolean pvp) {
        // 敌对生物一档；玩家一档（PvP 关着就没有）；其余生物一档，但先排除自己的宠物、坐骑和盔甲架。
        if (entity instanceof Enemy) {
            return Optional.of(TargetChoice.Tier.HOSTILE);
        }
        if (entity instanceof Player) {
            if (pvp) {
                return Optional.of(TargetChoice.Tier.PLAYER);
            }
            return Optional.empty();
        }
        if (entity instanceof ArmorStand || ownedBy(entity, player) || player.getVehicle() == entity
                || entity.hasPassenger(player)) {
            return Optional.empty();
        }
        return Optional.of(TargetChoice.Tier.CREATURE);
    }

    private static boolean ownedBy(LivingEntity entity, Player player) {
        // 驯服且主人是自己。
        if (!(entity instanceof OwnableEntity ownable) || ownable.getOwnerReference() == null) {
            return false;
        }
        return ownable.getOwnerReference().getUUID().equals(player.getUUID());
    }

    private static double angleDegrees(Vec3 forward, Vec3 toTarget) {
        // 两个方向的夹角；目标和相机重合时算正前方。
        double length = toTarget.length();
        if (length == 0) {
            return 0;
        }
        double cosine = Math.max(-1, Math.min(1, forward.normalize().dot(toTarget) / length));
        return Math.acos(cosine) * DEGREES_PER_RADIAN;
    }
}
