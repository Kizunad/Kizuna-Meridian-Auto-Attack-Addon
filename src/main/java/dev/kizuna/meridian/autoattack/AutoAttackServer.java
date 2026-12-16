package dev.kizuna.meridian.autoattack;

import dev.kizuna.meridian.combat.core.PressLimiter;
import dev.kizuna.meridian.combat.fabric.CombatFabric;
import dev.kizuna.meridian.combat.protocol.pb.CombatMessages.TechniquePress;
import dev.kizuna.meridian.technique.server.TechniqueHost;
import dev.kizuna.meridian.technique.server.TechniqueHostDirectory;
import dev.kizuna.meridian.technique.server.TechniqueHostEntrypoint;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.gamerule.v1.GameRuleBuilder;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.gamerules.GameRule;
import net.minecraft.world.level.gamerules.GameRuleCategory;
import net.minecraft.world.level.gamerules.GameRules;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 自动攻击的服务端：收到左键请求，用生物选功法的同一个 {@link dev.kizuna.meridian.technique.server.TechniqueSelector}
 * 替玩家挑一式，再经战斗界面和数字键同一条施放路径请求施放。挑不出就答「没有」，客户端只挥拳，不扣任何功法消耗。
 * 服主用游戏规则 {@code meridian_auto_attack:auto_attack} 关掉后一律答「已关闭」。
 */
public final class AutoAttackServer implements ModInitializer {
    /** 服务器开关，默认开。 */
    public static final GameRule<Boolean> ENABLED = GameRuleBuilder.forBoolean(true /* defaultValue */)
            .category(GameRuleCategory.PLAYER)
            .buildAndRegister(Identifier.fromNamespaceAndPath("meridian_auto_attack", "auto_attack"));
    /** 目标离玩家超过这么远一律不算（客户端选目标的上限是 16 格，这里留余量给延迟）。 */
    static final double MAX_TARGET_DISTANCE = 32;
    private static final int RULES_CHECK_TICKS = 20;
    private static final Logger LOGGER = LoggerFactory.getLogger("meridian_auto_attack");
    private final PressLimiter limiter = new PressLimiter();
    private final Map<UUID, AutoAttackPayloads.Rules> sentRules = new HashMap<>();
    private int ticks;

    @Override
    public void onInitialize() {
        // 登记包、收请求；进服推一次规则，之后每秒看一眼规则有没有变。
        AutoAttackPayloads.register();
        ServerPlayNetworking.registerGlobalReceiver(AutoAttackPayloads.Request.TYPE,
                (payload, context) -> receive(context.player(), payload));
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> pushRules(handler.player));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            limiter.disconnect(handler.player.getUUID());
            sentRules.remove(handler.player.getUUID());
        });
        ServerTickEvents.END_SERVER_TICK.register(this::checkRules);
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            limiter.clear();
            sentRules.clear();
        });
    }

    private void receive(ServerPlayer player, AutoAttackPayloads.Request request) {
        // 收包回调已在服务端线程；先限流，再答复。
        if (player.hasDisconnected() || !limiter.accept(player.getUUID(), System.nanoTime())) {
            return;
        }
        AutoAttackPayloads.Result result;
        try {
            result = answer(player, request);
        } catch (RuntimeException failure) {
            LOGGER.warn("自动攻击挑式失败：{}", player.getUUID(), failure);
            result = AutoAttackPayloads.Result.of(request.requestId(), AutoAttackOutcome.NONE, "");
        }
        if (ServerPlayNetworking.canSend(player, AutoAttackPayloads.Result.TYPE)) {
            ServerPlayNetworking.send(player, result);
        }
    }

    private AutoAttackPayloads.Result answer(ServerPlayer player, AutoAttackPayloads.Request request) {
        // 开关、目标、挑式依次检查；挑出一式就照数字键的路径请求施放。
        int id = request.requestId();
        if (!enabled(player)) {
            return AutoAttackPayloads.Result.of(id, AutoAttackOutcome.DISABLED, "");
        }
        Optional<LivingEntity> target = target(player, request.targetEntityId());
        Optional<TechniqueHost> host = hosts().resolve(player.getUUID());
        if (target.isEmpty() || host.isEmpty() || !finite(request)) {
            return AutoAttackPayloads.Result.of(id, AutoAttackOutcome.NONE, "");
        }
        long seed = player.getUUID().getLeastSignificantBits() ^ id;
        var choice = SelectorReadout.choose(player, target.get(), host.get().inspect(), seed);
        return switch (choice) {
            case SelectorReadout.Chosen chosen -> {
                String technique = chosen.technique().getId();
                CombatFabric.press(player, press(technique, request));
                yield AutoAttackPayloads.Result.of(id, AutoAttackOutcome.CAST, technique);
            }
            case SelectorReadout.Busy busy -> AutoAttackPayloads.Result.of(id, AutoAttackOutcome.BUSY, "");
            case SelectorReadout.Nothing nothing -> AutoAttackPayloads.Result.of(id, AutoAttackOutcome.NONE, "");
            case SelectorReadout.Unlearned unlearned ->
                    AutoAttackPayloads.Result.of(id, AutoAttackOutcome.UNLEARNED, "");
            case SelectorReadout.OutOfReach outOfReach ->
                    AutoAttackPayloads.Result.of(id, AutoAttackOutcome.OUT_OF_REACH, "");
        };
    }

    static Optional<LivingEntity> target(ServerPlayer player, int entityId) {
        // 同一世界、活着、不是自己、不太远；目标是玩家时还要这两个人之间能互相伤害（PvP、队伍）。
        if (entityId == AutoAttackPayloads.NO_TARGET) {
            return Optional.empty();
        }
        Entity entity = player.level().getEntity(entityId);
        if (!(entity instanceof LivingEntity living) || living == player || !living.isAlive()
                || living.isSpectator() || player.distanceTo(living) > MAX_TARGET_DISTANCE) {
            return Optional.empty();
        }
        if (living instanceof Player other && !player.canHarmPlayer(other)) {
            return Optional.empty();
        }
        return Optional.of(living);
    }

    private static boolean finite(AutoAttackPayloads.Request request) {
        // 方向分量必须是有限数，归一化交给施放路径。
        return Float.isFinite(request.moveX()) && Float.isFinite(request.moveZ());
    }

    private static TechniquePress press(String technique, AutoAttackPayloads.Request request) {
        // 和数字键一样的施放请求：式和移动方向。
        return TechniquePress.newBuilder()
                .setTechniqueId(technique)
                .setMoveX(request.moveX())
                .setMoveZ(request.moveZ())
                .build();
    }

    /**
     * 测试口：照左键请求的同一条路挑一式，只挑不放，返回挑出的式名；挑不出（正在放、没有能出的、够不着）时为空。
     * 正式请求每次都真施放，下一次就是「正在放」，测不了「多挑几次谁被挑中得多」，所以开这个口。
     */
    public static Optional<String> pick(ServerPlayer player, LivingEntity target, long seed) {
        // 宿主、身体、选式情境和正式请求一模一样，只是种子由调用方给。
        return hosts().resolve(player.getUUID())
                .map(host -> SelectorReadout.choose(player, target, host.inspect(), seed))
                .filter(SelectorReadout.Chosen.class::isInstance)
                .map(choice -> ((SelectorReadout.Chosen) choice).technique().getId());
    }

    private static TechniqueHostDirectory hosts() {
        // 和战斗界面施放时一样，每次从宿主入口取当前身体，不缓存。
        var entrypoints = FabricLoader.getInstance()
                .getEntrypoints(TechniqueHostEntrypoint.ENTRYPOINT_ID, TechniqueHostEntrypoint.class);
        return new TechniqueHostDirectory(entrypoints);
    }

    private static boolean enabled(ServerPlayer player) {
        // 游戏规则按玩家所在世界读。
        return player.level().getGameRules().get(ENABLED);
    }

    private void checkRules(MinecraftServer server) {
        // 每秒一次：规则变了就推给在线玩家，不变不发。
        ticks++;
        if (ticks % RULES_CHECK_TICKS != 0) {
            return;
        }
        server.getPlayerList().getPlayers().forEach(this::pushRules);
    }

    private void pushRules(ServerPlayer player) {
        // 客户端据此把开关置灰、决定玩家那一档有没有。
        var level = player.level();
        var rules = new AutoAttackPayloads.Rules(level.getGameRules().get(ENABLED),
                level.getGameRules().get(GameRules.PVP));
        if (rules.equals(sentRules.get(player.getUUID()))
                || !ServerPlayNetworking.canSend(player, AutoAttackPayloads.Rules.TYPE)) {
            return;
        }
        sentRules.put(player.getUUID(), rules);
        ServerPlayNetworking.send(player, rules);
    }
}
