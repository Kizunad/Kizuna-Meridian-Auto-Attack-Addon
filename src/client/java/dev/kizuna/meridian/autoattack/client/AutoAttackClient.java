package dev.kizuna.meridian.autoattack.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.kizuna.meridian.autoattack.AutoAttackOutcome;
import dev.kizuna.meridian.autoattack.AutoAttackPayloads;
import dev.kizuna.meridian.autoattack.AutoAttackSettings;
import dev.kizuna.meridian.autoattack.AutoAttackSettingsFile;
import dev.kizuna.meridian.autoattack.TargetChoice;
import dev.kizuna.meridian.combat.core.CombatDirection;
import dev.kizuna.meridian.combat.fabric.client.CombatAim;
import dev.kizuna.meridian.combat.fabric.client.CombatClient;
import dev.kizuna.meridian.combat.fabric.client.CombatHudAddons;
import dev.kizuna.meridian.combat.fabric.client.CombatLeftClick;
import dev.kizuna.meridian.combat.fabric.client.CombatPresses;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.event.client.player.ClientPreAttackCallback;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.entity.LivingEntity;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 自动攻击的客户端：开关占用左键；架势内按左键先选目标，没有目标就原版挥拳；有目标就请服务端挑一式。
 * 服务端答「没有能出的」时也照原版挥拳，不发施放请求；玩家可以在设置里关掉这一下挥拳。按住左键时等上一次有了答复、正在放的式走到收招段再请求下一次。
 */
public final class AutoAttackClient implements ClientModInitializer {
    /** 两次请求之间至少隔这么久，按住时不连发空请求。 */
    private static final long MIN_INTERVAL_MILLIS = 250;
    /** 服务端限流丢掉的请求不会有答复，等这么久还没有就不再等。 */
    private static final long ANSWER_TIMEOUT_MILLIS = 1000;
    private static final long NANOS_PER_MILLI = 1_000_000;
    /** 同一条提示这么久内不重复。 */
    private static final long HINT_REPEAT_MILLIS = 3000;
    private static final String STANCE_KEY = "key.meridian_combat.stance";
    private static final Logger LOGGER = LoggerFactory.getLogger("meridian_auto_attack");
    private static AutoAttackClient instance;
    private KeyMapping toggleKey;
    private CombatLeftClick.Claim claim;
    private AutoAttackPayloads.Rules rules = new AutoAttackPayloads.Rules(true, false);
    private int nextRequestId = 1;
    private int awaiting;
    private long lastRequestMillis;
    private boolean queuedClick;
    private String lastTarget = "";
    private final AutoAttackSettingsFile file = new AutoAttackSettingsFile(FabricLoader.getInstance().getConfigDir()
            .resolve("kizuna-meridian-auto-attack.json"));
    private final List<Runnable> listeners = new ArrayList<>();
    private AutoAttackSettings settings = AutoAttackSettings.DEFAULT;
    private boolean unreadable;
    /** 上一 tick 左键占用者读到的范围：INACTIVE 表示架势外或开着界面。 */
    private CombatLeftClick.Scope lastScope = CombatLeftClick.Scope.INACTIVE;
    private final Map<String, Long> hintShownMillis = new HashMap<>();
    private Component lastHint = Component.empty();

    @Override
    public void onInitializeClient() {
        // 先读本地设置；按键登记在「经脉战斗」分类；收答复和规则；状态行写开关和目标名。包类型由两端共用的主入口登记。
        load();
        toggleKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.meridian_auto_attack.toggle",
                InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_J, CombatClient.keyCategory()));
        ClientPlayNetworking.registerGlobalReceiver(AutoAttackPayloads.Result.TYPE,
                (payload, context) -> result(context.client(), payload));
        ClientPlayNetworking.registerGlobalReceiver(AutoAttackPayloads.Rules.TYPE,
                (payload, context) -> rules(context.client(), payload));
        // 断线回调从网络线程来，换到客户端主线程再清。
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(() -> disconnect()));
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
        ClientPreAttackCallback.EVENT.register(this::outsideStance);
        CombatHudAddons.statusLine(this::status);
        instance = this;
    }

    static AutoAttackClient instance() {
        // 客户端测试经它读开关；初始化前为空。
        return instance;
    }

    AutoAttackPayloads.Rules rules() {
        // 最近一次收到的服务端规则。
        return rules;
    }

    private void load() {
        // 设置文件损坏：原件保留，本会话用缺省设置，进世界后提示一次。
        try {
            settings = file.load();
        } catch (IOException failure) {
            unreadable = true;
            LOGGER.warn("自动攻击设置无法读取", failure);
        }
    }

    AutoAttackSettings settings() {
        // 当前生效的本地设置。
        return settings;
    }

    Component edit(UnaryOperator<AutoAttackSettings> change) {
        // 设置页的修改：先在内存里生效再写盘；写上了返回空文字，没写上说明只在本会话生效。
        settings = change.apply(settings);
        changed();
        if (!file.writable()) {
            return Component.translatable("message.meridian_auto_attack.session_only");
        }
        try {
            file.save(settings);
            return Component.empty();
        } catch (IOException failure) {
            LOGGER.warn("自动攻击设置保存失败", failure);
            return Component.translatable("message.meridian_auto_attack.save_failed");
        }
    }

    AutoCloseable subscribe(Runnable listener) {
        // 设置页订阅开关、规则和设置的变化，切页或关窗时释放。
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    private void changed() {
        // 设置页跟着重排。
        List.copyOf(listeners).forEach(Runnable::run);
    }

    Component toggleKeyName() {
        // 玩家给开关绑的键。
        return toggleKey.getTranslatedKeyMessage();
    }

    private void tick(Minecraft client) {
        // 开关键在架势内外都能按。
        while (toggleKey.consumeClick()) {
            toggle(client);
        }
        if (unreadable && client.player != null) {
            unreadable = false;
            actionbar(client, Component.translatable("message.meridian_auto_attack.file_protected"));
        }
    }

    private boolean outsideStance(Minecraft client, LocalPlayer player, int clicks) {
        // 自动攻击开着但人在架势外：左键归原版，新按下时提示一次要先进架势。架势内左键被战斗界面先取走，这里收不到。
        // 按点击次数算，不看「此刻按着」：一下快点可能在两个 tick 之间就按下又松开了。不拦原版攻击。
        if (clicks > 0 && on() && lastScope == CombatLeftClick.Scope.INACTIVE && client.gui.screen() == null
                && player != null && player.isAlive()) {
            hint(client, Component.translatable("message.meridian_auto_attack.outside_stance", stanceKeyName(client)));
        }
        return false;
    }

    private static Component stanceKeyName(Minecraft client) {
        // 玩家给进出架势绑的键；找不到（战斗界面改了键名）时退回键名本身。
        return Arrays.stream(client.options.keyMappings)
                .filter(mapping -> STANCE_KEY.equals(mapping.getName()))
                .findFirst()
                .map(KeyMapping::getTranslatedKeyMessage)
                .orElse(Component.translatable(STANCE_KEY));
    }

    private void hint(Minecraft client, Component message) {
        // 动作栏提示；同一条 3 秒内不重复。
        String key = message.getContents() instanceof TranslatableContents translatable ? translatable.getKey()
                : message.getString();
        long now = nowMillis();
        Long shown = hintShownMillis.get(key);
        if (shown != null && now - shown < HINT_REPEAT_MILLIS) {
            return;
        }
        hintShownMillis.put(key, now);
        lastHint = message;
        actionbar(client, message);
    }

    Component lastHint() {
        // 客户端测试读最近一次提示。
        return lastHint;
    }

    void toggle(Minecraft client) {
        // 按键和设置页的勾选框走同一条。服务器关着时不让开；打开就占用左键（左键连招若开着会被顶掉）。
        if (on()) {
            release();
            actionbar(client, Component.translatable("message.meridian_auto_attack.off"));
            return;
        }
        if (!rules.enabled()) {
            actionbar(client, Component.translatable("message.meridian_auto_attack.disabled"));
            return;
        }
        claim = CombatLeftClick.claim(new Owner());
        changed();
        actionbar(client, Component.translatable("message.meridian_auto_attack.on"));
    }

    boolean on() {
        // 开着而且还占着左键。
        return claim != null && claim.active();
    }

    private void release() {
        // 归还左键，丢掉等着的答复和记着的点击。
        if (claim != null) {
            claim.close();
            claim = null;
        }
        awaiting = 0;
        queuedClick = false;
        lastTarget = "";
        changed();
    }

    private void disconnect() {
        // 断线关掉开关；规则等下一个服务器推。
        release();
        rules = new AutoAttackPayloads.Rules(true, false);
    }

    private void rules(Minecraft client, AutoAttackPayloads.Rules next) {
        // 服务器关掉自动攻击时立即关开关并说明。
        rules = next;
        if (!next.enabled() && on()) {
            release();
            actionbar(client, Component.translatable("message.meridian_auto_attack.disabled"));
        }
        changed();
    }

    private void attack(Minecraft client) {
        // 选目标：没有就原版挥拳、不发请求；有就请服务端挑式。越肩视角先转向目标，第一人称不动玩家的视角，式朝准星方向出。
        Optional<LivingEntity> target = AutoAttackTargets.choose(client, TargetChoice.Reach.DEFAULT, rules.pvp(),
                settings);
        lastRequestMillis = nowMillis();
        if (target.isEmpty()) {
            lastTarget = "";
            swing();
            return;
        }
        lastTarget = target.get().getName().getString();
        if (!client.options.getCameraType().isFirstPerson()) {
            CombatAim.face(target.get());
        }
        CombatDirection direction = CombatPresses.direction();
        awaiting = nextRequestId++;
        ClientPlayNetworking.send(new AutoAttackPayloads.Request(awaiting, target.get().getId(),
                direction.x(), direction.z()));
    }

    private void swing() {
        // 没有能出的式：按设置原版挥一下拳，或者什么也不做。
        if (settings.whenUnreachable() == AutoAttackSettings.WhenUnreachable.SWING) {
            CombatLeftClick.vanillaAttack();
        }
    }

    private void result(Minecraft client, AutoAttackPayloads.Result result) {
        // 只认最后一次请求的答复；「没有」就按设置挥拳。
        if (result.requestId() != awaiting) {
            return;
        }
        awaiting = 0;
        switch (result.decoded()) {
            case NONE -> swing();
            case UNLEARNED -> {
                // 学会的式里没有一式是攻击类（新角色只有守式）：照样挥拳，并说明是还没学会能打的式。
                swing();
                hint(client, Component.translatable("message.meridian_auto_attack.unlearned"));
            }
            case OUT_OF_REACH -> {
                // 有攻击式但目标太远：照样对空挥拳（用户 12-10 定的），并说明是够不着。
                swing();
                hint(client, Component.translatable("message.meridian_auto_attack.out_of_reach"));
            }
            case DISABLED -> {
                release();
                actionbar(client, Component.translatable("message.meridian_auto_attack.disabled"));
            }
            case CAST, BUSY -> {
                // 出招照常由施放条和动作栏反馈；正在放的式走完前不再请求。
            }
        }
    }

    private Optional<Component> status() {
        // 开着时写「自动攻击」，选到目标时后面跟目标名。
        if (!on()) {
            return Optional.empty();
        }
        var line = Component.translatable("hud.meridian_auto_attack.on");
        if (!lastTarget.isEmpty()) {
            line.append(" ").append(Component.translatable("hud.meridian_auto_attack.target", lastTarget));
        }
        return Optional.of(line);
    }

    private static long nowMillis() {
        // 单调时钟。
        return System.nanoTime() / NANOS_PER_MILLI;
    }

    private static void actionbar(Minecraft client, Component message) {
        // 操作反馈用动作栏。
        if (client.player != null) {
            client.player.sendOverlayMessage(message);
        }
    }

    /** 左键占用者：点一下请求一次，按住时等上一次结了再请求。 */
    private final class Owner implements CombatLeftClick.Owner {
        @Override
        public void tick(CombatLeftClick.Input input) {
            // 离开架势或开了界面：丢掉记着的点击。
            lastScope = input.scope();
            if (input.scope() == CombatLeftClick.Scope.INACTIVE) {
                queuedClick = false;
                return;
            }
            if (input.clicks() > 0) {
                queuedClick = true;
            }
            boolean wanted = queuedClick || input.held() == CombatLeftClick.Held.DOWN;
            long sinceLast = nowMillis() - lastRequestMillis;
            if (awaiting != 0 && sinceLast >= ANSWER_TIMEOUT_MILLIS) {
                awaiting = 0;
            }
            boolean ready = awaiting == 0 && !CombatPresses.occupied() && sinceLast >= MIN_INTERVAL_MILLIS;
            if (wanted && ready) {
                queuedClick = false;
                attack(Minecraft.getInstance());
            }
        }

        @Override
        public void revoked() {
            // 被左键连招顶掉：开关跟着关。
            claim = null;
            awaiting = 0;
            queuedClick = false;
            lastTarget = "";
            changed();
            actionbar(Minecraft.getInstance(), Component.translatable("message.meridian_auto_attack.taken"));
        }
    }
}
