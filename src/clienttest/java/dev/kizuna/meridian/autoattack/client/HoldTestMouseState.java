package dev.kizuna.meridian.autoattack.client;

/**
 * 测试专用（不放进 mixin 包：Mixin 不许直接引用 mixin 包里的类）：记下从 MouseHandler.onButton 进来的鼠标键按下/松开。Fabric 测试输入只调这个回调，
 * GLFW 的硬件状态不变，战斗界面按 glfwGetMouseButton 读「按住」在测试里永远读成没按；
 * 这里让测试里的「按住」和真鼠标一样被读到。只在客户端测试里装，不改产品行为。
 */
public final class HoldTestMouseState {
    private static final int BUTTONS = 8;
    private static final boolean[] DOWN = new boolean[BUTTONS];

    private HoldTestMouseState() {
    }

    public static synchronized void set(int button, boolean down) {
        if (button >= 0 && button < BUTTONS) {
            DOWN[button] = down;
        }
    }

    public static synchronized boolean down(int button) {
        return button >= 0 && button < BUTTONS && DOWN[button];
    }
}
