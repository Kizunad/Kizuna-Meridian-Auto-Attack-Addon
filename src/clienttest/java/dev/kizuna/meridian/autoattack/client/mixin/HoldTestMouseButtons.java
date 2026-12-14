package dev.kizuna.meridian.autoattack.client.mixin;

import dev.kizuna.meridian.autoattack.client.HoldTestMouseState;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonInfo;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 测试专用：鼠标键回调进来时记下按下/松开，见 {@link HoldTestMouseState}。 */
@Mixin(MouseHandler.class)
abstract class HoldTestMouseButtons {
    @Inject(method = "onButton", at = @At("HEAD"))
    private void autoAttackTest$record(long window, MouseButtonInfo button, int action, CallbackInfo callback) {
        if (action == GLFW.GLFW_PRESS) {
            HoldTestMouseState.set(button.button(), true);
        } else if (action == GLFW.GLFW_RELEASE) {
            HoldTestMouseState.set(button.button(), false);
        }
    }
}
