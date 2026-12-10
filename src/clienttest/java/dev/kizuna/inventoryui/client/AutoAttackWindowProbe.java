package dev.kizuna.inventoryui.client;

import dev.kizuna.inventoryui.window.UiWindowManager.Rect;
import dev.kizuna.inventoryui.window.UiWindowManager.WindowState;
import io.wispforest.owo.ui.container.FlowLayout;
import java.util.Optional;
import net.minecraft.client.Minecraft;

/** 测试里读连招窗口的实际组件树和入口格的位置，不给界面框架加调试接口。 */
public final class AutoAttackWindowProbe {
    private AutoAttackWindowProbe() {
        // 只读。
    }

    public static Optional<FlowLayout> root(String windowType) {
        // 这类窗口开着时返回它的组件树根。
        var runtime = InventoryUiClient.runtime();
        return runtime.workspace().windowBar().stream()
                .filter(state -> state.key().windowType().equals(windowType))
                .map(WindowState::key)
                .map(runtime::view)
                .findFirst()
                .map(view -> view.adapter.rootComponent);
    }

    public static Optional<Rect> entry(String feature) {
        // 新版 E 背包左侧入口列里这个功能的格子。
        var window = Minecraft.getInstance().getWindow();
        return new EntryRail(InventoryUiClient.runtime())
                .bounds(window.getGuiScaledWidth(), window.getGuiScaledHeight(), feature);
    }
}
