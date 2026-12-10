package dev.kizuna.meridian.autoattack.client;

import dev.kizuna.inventoryui.client.ClientRuntime;
import dev.kizuna.inventoryui.theme.ThemeTokens;
import dev.kizuna.meridian.autoattack.AutoAttackSettings;
import dev.kizuna.meridian.autoattack.TargetChoice;
import dev.kizuna.meridian.combo.client.api.ComboWindowPage;
import dev.kizuna.meridian.combo.client.api.PageButton;
import dev.kizuna.meridian.combo.client.api.PageWidgets;
import io.wispforest.owo.ui.component.LabelComponent;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.container.UIContainers;
import io.wispforest.owo.ui.core.Insets;
import io.wispforest.owo.ui.core.Sizing;
import io.wispforest.owo.ui.core.UIComponent;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/** 连招窗口里的「自动攻击」页：开关（和按键是同一个）、三档目标、够不着时挥不挥拳。勾选即时生效并写进本地设置。 */
public final class AutoAttackPage implements ComboWindowPage {
    @Override
    public Component title() {
        // 页签名。
        return Component.translatable("meridian_auto_attack.ui.title");
    }

    @Override
    public Content create(ClientRuntime runtime) {
        // 每次切到这一页按当前状态建一份。
        return new Panel(runtime, AutoAttackClient.instance());
    }

    /** 一页的内容；开关、规则或设置变了就重排。 */
    private static final class Panel extends FlowLayout implements Content {
        private static final int SECTION_GAP = 4;
        private static final int STATUS_HEIGHT = 10;
        private static final int SCROLLBAR = 4;
        private final ClientRuntime runtime;
        private final AutoAttackClient owner;
        private final FlowLayout rows = UIContainers.verticalFlow(Sizing.fill(PageWidgets.FULL), Sizing.content());
        private final LabelComponent status;
        private final AutoCloseable subscription;

        Panel(ClientRuntime runtime, AutoAttackClient owner) {
            // 上面可滚动的各项，底下一行写保存问题。
            super(Sizing.fill(PageWidgets.FULL), Sizing.fill(PageWidgets.FULL), Algorithm.VERTICAL);
            this.runtime = runtime;
            this.owner = owner;
            gap(PageWidgets.GAP);
            rows.gap(PageWidgets.GAP);
            rows.padding(Insets.right(SCROLLBAR));
            status = PageWidgets.label(runtime, Component.empty(), ThemeTokens.WARNING);
            var footer = UIContainers.verticalFlow(Sizing.fill(PageWidgets.FULL), Sizing.fixed(STATUS_HEIGHT));
            footer.child(status);
            child(PageWidgets.scroll(runtime, rows));
            child(footer);
            subscription = owner.subscribe(this::refresh);
            refresh();
        }

        private void refresh() {
            // 整批换行，只排一次，滚动位置不动。
            rows.<FlowLayout>configure(list -> fill());
        }

        private void fill() {
            // 三段依次排；服务器关了自动攻击或 PvP 时对应的勾选灰掉，下面写原因。
            rows.clearChildren();
            var rules = owner.rules();
            rows.child(check("auto-toggle", "toggle", owner.on(), () -> owner.toggle(Minecraft.getInstance()))
                    .enabled(rules.enabled()));
            if (rules.enabled()) {
                rows.child(hint(Component.translatable("meridian_auto_attack.ui.toggle_key", owner.toggleKeyName())));
            } else {
                rows.child(hint(Component.translatable("message.meridian_auto_attack.disabled")));
            }
            rows.child(section("targets"));
            rows.child(tier(TargetChoice.Tier.HOSTILE, "hostile"));
            rows.child(tier(TargetChoice.Tier.CREATURE, "creature"));
            rows.child(tier(TargetChoice.Tier.PLAYER, "player").enabled(rules.pvp()));
            if (!rules.pvp()) {
                rows.child(hint(Component.translatable("meridian_auto_attack.ui.player_pvp_off")));
            }
            rows.child(hint(Component.translatable("meridian_auto_attack.ui.order")));
            rows.child(section("swing_title"));
            boolean swing = owner.settings().whenUnreachable() == AutoAttackSettings.WhenUnreachable.SWING;
            rows.child(check("auto-swing", "swing", swing,
                    () -> status.text(owner.edit(AutoAttackSettings::swingToggled))));
        }

        private PageButton tier(TargetChoice.Tier tier, String key) {
            // 一档目标的勾选框。
            return check("auto-" + key, key, owner.settings().allows(tier),
                    () -> status.text(owner.edit(settings -> settings.toggled(tier))));
        }

        private PageButton check(String id, String key, boolean checked, Runnable action) {
            // 一行勾选框。
            var button = PageWidgets.check(runtime, Component.translatable("meridian_auto_attack.ui." + key), checked,
                    action);
            button.id(id);
            return button;
        }

        private UIComponent section(String key) {
            // 一段的标题，和上一段隔开一点。
            return PageWidgets.title(runtime, Component.translatable("meridian_auto_attack.ui." + key))
                    .margins(Insets.top(SECTION_GAP));
        }

        private UIComponent hint(Component text) {
            // 灰色说明，放不下就换行。
            return PageWidgets.label(runtime, text, ThemeTokens.MUTED_TEXT);
        }

        @Override
        public UIComponent component() {
            // 整页就是这个组件。
            return this;
        }

        @Override
        public void close() {
            // 切页或关窗释放订阅；句柄只是从列表里移除自己，抛了说明有错，直接报出来。
            try {
                subscription.close();
            } catch (Exception failure) {
                throw new IllegalStateException("释放订阅失败", failure);
            }
        }
    }
}
