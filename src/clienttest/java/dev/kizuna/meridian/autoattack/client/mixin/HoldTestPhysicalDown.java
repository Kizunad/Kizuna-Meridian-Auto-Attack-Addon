package dev.kizuna.meridian.autoattack.client.mixin;

import dev.kizuna.meridian.autoattack.client.HoldTestMouseState;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** 测试专用：战斗界面读鼠标键「按着没有」时，改读回调记下的状态，见 {@link HoldTestMouseState}。 */
@Mixin(targets = "dev.kizuna.meridian.combat.fabric.client.CombatScreenInput")
abstract class HoldTestPhysicalDown {
    @Inject(method = "physicalDown", at = @At("HEAD"), cancellable = true)
    private static void autoAttackTest$simulated(Minecraft client, InputConstants.Key key,
                                                 CallbackInfoReturnable<Boolean> callback) {
        if (key.getType() == InputConstants.Type.MOUSE) {
            callback.setReturnValue(HoldTestMouseState.down(key.getValue()));
        }
    }
}
