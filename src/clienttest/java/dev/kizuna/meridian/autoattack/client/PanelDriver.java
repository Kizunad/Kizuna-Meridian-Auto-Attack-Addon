package dev.kizuna.meridian.autoattack.client;

import dev.kizuna.inventoryui.client.AutoAttackWindowProbe;
import dev.kizuna.meridian.combo.client.api.PageButton;
import io.wispforest.owo.ui.container.ScrollContainer;
import io.wispforest.owo.ui.core.UIComponent;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.fabricmc.loader.api.FabricLoader;
import org.lwjgl.glfw.GLFW;

/**
 * 设置页截图用的鼠标：移到组件上、点、截图，全部从 GLFW 回调进来。每一步记下「图名、光标像素坐标、说明」，
 * 写进运行目录的 panel-steps.tsv，拼片时按它画光标、烧说明。
 */
final class PanelDriver {
    static final String WINDOW = "meridian_combo:combo_window";
    private static final int SETTLE_TICKS = 6;
    private final ClientGameTestContext context;
    private final List<String> steps = new ArrayList<>();
    private double cursorX;
    private double cursorY;

    /** 组件中心的窗口像素坐标。 */
    record Point(double x, double y) { }

    PanelDriver(ClientGameTestContext context) {
        this.context = context;
    }

    void click(String id, String caption) {
        // 先停在组件上截一张，再点下去截一张。
        hover(id);
        shot(caption);
        context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        context.waitTicks(SETTLE_TICKS);
        shot(caption);
    }

    void press(String id) {
        // 只点不截。
        hover(id);
        context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        context.waitTicks(2);
    }

    void hover(String id) {
        // 不在视野里就先滚过去。
        context.runOnClient(client -> {
            UIComponent target = find(id);
            for (var parent = target.parent(); parent != null; parent = parent.parent()) {
                if (parent instanceof ScrollContainer<?> scroll) {
                    scroll.scrollTo(target);
                }
            }
        });
        context.waitTicks(SETTLE_TICKS);
        move(context.computeOnClient(client -> {
            UIComponent target = find(id);
            return new Point(target.x() + target.width() / 2.0, target.y() + target.height() / 2.0);
        }));
    }

    void move(Point gui) {
        // 界面坐标换成窗口像素。
        double scale = context.computeOnClient(client -> (double) client.getWindow().getGuiScale());
        cursorX = gui.x() * scale;
        cursorY = gui.y() * scale;
        context.getInput().setCursorPos(cursorX, cursorY);
        context.waitTicks(2);
    }

    void shot(String caption) {
        // 连续编号，拼片时按名字排序。
        context.runOnClient(client -> client.gui.toastManager().clear());
        String name = String.format("auto-panel-%03d", steps.size());
        context.takeScreenshot(TestScreenshotOptions.of(name).disableCounterPrefix());
        steps.add(String.join("\t", name, Long.toString(Math.round(cursorX)), Long.toString(Math.round(cursorY)),
                caption));
    }

    static UIComponent find(String id) {
        // 找不到说明界面没按预期排出来。
        return AutoAttackWindowProbe.root(WINDOW)
                .map(root -> root.childById(UIComponent.class, id))
                .orElseThrow(() -> new AssertionError("连招窗口里没有 " + id));
    }

    static boolean present(String id) {
        // 这个组件现在在不在。
        return AutoAttackWindowProbe.root(WINDOW).map(root -> root.childById(UIComponent.class, id) != null).orElse(false);
    }

    static PageButton button(String id) {
        // 按钮的状态（能不能点、勾没勾、写什么）。
        return (PageButton) find(id);
    }

    void write() {
        // 给拼片脚本用。
        Path file = FabricLoader.getInstance().getGameDir().resolve("panel-steps.tsv");
        try {
            Files.write(file, steps);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
