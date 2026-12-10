package dev.kizuna.meridian.autoattack.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.kizuna.meridian.autoattack.AutoAttackOutcome;
import dev.kizuna.meridian.autoattack.AutoAttackPayloads;
import dev.kizuna.meridian.autoattack.TargetChoice;
import dev.kizuna.meridian.combat.core.CombatDirection;
import dev.kizuna.meridian.combat.fabric.client.CombatAim;
import dev.kizuna.meridian.combat.fabric.client.CombatClient;
import dev.kizuna.meridian.combat.fabric.client.CombatHudAddons;
import dev.kizuna.meridian.combat.fabric.client.CombatLeftClick;
import dev.kizuna.meridian.combat.fabric.client.CombatPresses;
import java.util.Optional;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.LivingEntity;
import org.lwjgl.glfw.GLFW;

/**
 * 自动攻击的客户端：开关占用左键；架势内按左键先选目标，没有目标就原版挥拳；有目标就请服务端挑一式。
 * 服务端答「没有能出的」时也照原版挥拳，不发施放请求。按住左键时等上一次有了答复、正在放的式走到收招段再请求下一次。
 */
public final class AutoAttackClient implements ClientModInitializer {
    /** 两次请求之间至少隔这么久，按住时不连发空请求。 */
    private static final long MIN_INTERVAL_MILLIS = 250;
    /** 服务端限流丢掉的请求不会有答复，等这么久还没有就不再等。 */
    private static final long ANSWER_TIMEOUT_MILLIS = 1000;
    private static final long NANOS_PER_MILLI = 1_000_000;
    private static AutoAttackClient instance;
    private KeyMapping toggleKey;
    private CombatLeftClick.Claim claim;
    private AutoAttackPayloads.Rules rules = new AutoAttackPayloads.Rules(true, false);
    private int nextRequestId = 1;
    private int awaiting;
    private long lastRequestMillis;
    private boolean queuedClick;
    private String lastTarget = "";

    @Override
    public void onInitializeClient() {
        // 按键登记在「经脉战斗」分类；收答复和规则；状态行写开关和目标名。包类型由两端共用的主入口登记。
        toggleKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.meridian_auto_attack.toggle",
                InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_J, CombatClient.keyCategory()));
        ClientPlayNetworking.registerGlobalReceiver(AutoAttackPayloads.Result.TYPE,
                (payload, context) -> result(context.client(), payload));
        ClientPlayNetworking.registerGlobalReceiver(AutoAttackPayloads.Rules.TYPE,
                (payload, context) -> rules(context.client(), payload));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> disconnect());
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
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

    private void tick(Minecraft client) {
        // 开关键在架势内外都能按。
        while (toggleKey.consumeClick()) {
            toggle(client);
        }
    }

    private void toggle(Minecraft client) {
        // 服务器关着时不让开；打开就占用左键（左键连招若开着会被顶掉）。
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
    }

    private void attack(Minecraft client) {
        // 选目标：没有就原版挥拳、不发请求；有就转向它并请服务端挑式。
        Optional<LivingEntity> target = AutoAttackTargets.choose(client, TargetChoice.Reach.DEFAULT, rules.pvp());
        lastRequestMillis = nowMillis();
        if (target.isEmpty()) {
            lastTarget = "";
            CombatLeftClick.vanillaAttack();
            return;
        }
        lastTarget = target.get().getName().getString();
        CombatAim.face(target.get());
        CombatDirection direction = CombatPresses.direction();
        awaiting = nextRequestId++;
        ClientPlayNetworking.send(new AutoAttackPayloads.Request(awaiting, target.get().getId(),
                direction.x(), direction.z()));
    }

    private void result(Minecraft client, AutoAttackPayloads.Result result) {
        // 只认最后一次请求的答复；「没有」就原版挥拳。
        if (result.requestId() != awaiting) {
            return;
        }
        awaiting = 0;
        switch (result.decoded()) {
            case NONE -> CombatLeftClick.vanillaAttack();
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
            actionbar(Minecraft.getInstance(), Component.translatable("message.meridian_auto_attack.taken"));
        }
    }
}
