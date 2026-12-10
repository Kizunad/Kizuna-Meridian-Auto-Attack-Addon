package dev.kizuna.meridian.autoattack.client.mixin;

import dev.kizuna.meridian.autoattack.client.AutoAttackClientTest;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.monster.zombie.Husk;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 测试录像用的侧前方机位：人物和目标尸壳都在画面里，目标远时机位跟着拉远。只在客户端测试里装。 */
@Mixin(Camera.class)
abstract class AutoAttackRecordingCamera {
    /** 机位偏离人物正前方的角度（度），斜着看能同时看到正脸和出拳方向。 */
    private static final float SIDE_ANGLE = 70;
    private static final float HALF_TURN = 180;
    /** 附近没有尸壳时，取景中心在人物正前方多远。 */
    private static final double FOCUS_AHEAD = 0.9;
    private static final double FOCUS_HEIGHT = 1.0;
    /** 有目标时取景中心放在人物和尸壳正中间。 */
    private static final double MIDPOINT = 0.5;
    private static final double DISTANCE = 4.2;
    /** 人物和尸壳每隔一格，机位再往后退多少格，远处的尸壳也进画面。 */
    private static final double DISTANCE_PER_GAP = 0.6;
    private static final double LIFT = 0.9;
    /** 找取景目标尸壳的半径（格），比测试里放得最远的尸壳还远。 */
    private static final double SEARCH_RADIUS = 16;

    @Shadow private boolean detached;
    @Shadow protected abstract void setRotation(float yaw, float pitch);
    @Shadow protected abstract void setPosition(Vec3 position);

    @Inject(method = "alignWithEntity", at = @At("HEAD"), cancellable = true)
    private void recordFromSide(CallbackInfo callback) {
        // 录像期间换成固定的侧前方机位；人物模型、动作都照常来自本地玩家，只改相机位置。
        var player = Minecraft.getInstance().player;
        if (!AutoAttackClientTest.recording() || player == null) {
            return;
        }
        float yaw = player.getYRot();
        Vec3 ground = player.position().add(Vec3.directionFromRotation(0, yaw).scale(FOCUS_AHEAD));
        double distance = DISTANCE;
        Husk target = nearestHusk(player);
        if (target != null) {
            ground = player.position().lerp(target.position(), MIDPOINT);
            distance += player.distanceTo(target) * DISTANCE_PER_GAP;
        }
        Vec3 focus = ground.add(0, FOCUS_HEIGHT, 0);
        Vec3 eye = focus.add(Vec3.directionFromRotation(0, yaw + SIDE_ANGLE).scale(distance)).add(0, LIFT, 0);
        float pitch = (float) Math.toDegrees(Math.atan2(LIFT, distance));
        setRotation(yaw + SIDE_ANGLE + HALF_TURN, pitch);
        setPosition(eye);
        detached = true;
        callback.cancel();
    }

    private static Husk nearestHusk(LocalPlayer player) {
        // 测试场景里只有一只尸壳当目标；没找到返回 null，机位退回只看人物前方。
        Husk nearest = null;
        for (Husk husk : player.level().getEntitiesOfClass(Husk.class,
                player.getBoundingBox().inflate(SEARCH_RADIUS))) {
            if (nearest == null || player.distanceTo(husk) < player.distanceTo(nearest)) {
                nearest = husk;
            }
        }
        return nearest;
    }
}
