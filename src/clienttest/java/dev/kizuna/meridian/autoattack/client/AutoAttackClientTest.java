package dev.kizuna.meridian.autoattack.client;

import static org.apache.commons.lang3.Validate.isTrue;

import dev.kizuna.meridian.combat.core.CombatInput;
import dev.kizuna.meridian.combat.fabric.client.CombatPresses;
import dev.kizuna.meridian.combat.fabric.client.CombatSlotAccess;
import dev.kizuna.meridian.combat.fabric.client.CombatStanceEvents;
import dev.kizuna.meridian.human.fabric.HumanDebugHost;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.DebugQi;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.DebugQiMode;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode;
import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.fabric.client.TechniqueCastStatusClient;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastStatus;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueFailure;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.monster.zombie.Husk;
import net.minecraft.world.entity.player.ChatVisiblity;
import net.minecraft.world.level.GameType;
import org.lwjgl.glfw.GLFW;

/**
 * 真客户端验收自动攻击：按 R 进架势、按 J 开自动攻击、点左键，全部从 GLFW 回调进来。
 * 尸壳贴身时服务端挑出学会的拳并起手；尸壳远在拳够不着处时只原版挥拳、没有任何起手；
 * 服主关掉规则后开关自动关、再按 J 也开不起来，左键回到原版。过程每两 tick 截一张图，供拼审片 mp4。
 * 目标用尸壳而不是僵尸：僵尸正午会着火，火焰把整个画面挡住。
 */
public final class AutoAttackClientTest implements FabricClientGameTest {
    private static final String CRUSHING = "meridian_villager:crushing_fist";
    private static final String FIST_NAMESPACE = "meridian_villager:";
    private static final double STAND_Y = 65;
    private static final double CLOSE_DISTANCE = 1.8;
    private static final double FAR_DISTANCE = 9;
    private static final int SETTLE_TICKS = 10;
    private static final int FRAME_TICKS = 2;
    private static final int STEP_TICKS = 120;
    private static final int COOLDOWN_TICKS = 40;
    /** 远处那一下：答复回来、挥完拳，这段时间里不该有任何起手。 */
    private static final int SWING_WATCH_TICKS = 30;
    private static final int RULES_TICKS = 60;
    private static final int FULL_FOOD = 20;
    private final List<String> started = Collections.synchronizedList(new ArrayList<>());
    private final List<String> rejected = Collections.synchronizedList(new ArrayList<>());
    private CombatInput.State stance = CombatInput.State.OUTSIDE;
    private int swings;
    private boolean swingingLastTick;
    private int frame;
    /** 布置完场景后置位，测试用机位 mixin 据此换成侧前方机位。 */
    private static volatile boolean recording;

    @Override
    public void runTest(ClientGameTestContext context) {
        // 一个世界里依次验收：够得着出招、够不着只挥拳、服主关掉。
        TechniqueCastStatusClient.addListener(new Recorder());
        CombatStanceEvents.CHANGED.register(state -> stance = state);
        ClientTickEvents.END_CLIENT_TICK.register(this::countSwing);
        try (var world = context.worldBuilder().create()) {
            prepare(context, world);
            enterStance(context);
            castsInReach(context);
            swingsOutOfReach(context, world);
            serverRuleOff(context, world);
        }
    }

    private void countSwing(Minecraft client) {
        // 原版挥拳的上升沿计一次。
        boolean swinging = client.player != null && client.player.swinging;
        if (swinging && !swingingLastTick) {
            swings++;
        }
        swingingLastTick = swinging;
    }

    private void prepare(ClientGameTestContext context, TestSingleplayerContext world) {
        // 平地、正午；开脉补元后学碎石拳；正前方放一只不动的尸壳。
        world.getConnection().waitForChunksRender();
        var server = world.getServer();
        server.runCommand("fill -12 64 -12 12 70 12 air");
        server.runCommand("fill -12 63 -12 12 63 12 stone");
        server.runCommand("time set noon");
        server.runCommand("weather clear");
        server.runCommand("gamerule spawn_mobs false");
        server.runCommand("meridian opening complete @a all");
        server.runOnServer(AutoAttackClientTest::trainAndStage);
        context.runOnClient(client -> client.options.setCameraType(CameraType.THIRD_PERSON_BACK));
        context.getInput().lookAt(0, 0);
        context.waitFor(client -> knows(CRUSHING));
        context.waitTicks(SETTLE_TICKS);
        tidyScreen(context);
    }

    public static boolean recording() {
        // 给测试机位 mixin 读：场景布置好以后才换机位。
        return recording;
    }

    private static void tidyScreen(ClientGameTestContext context) {
        // 清掉开脉进度弹窗和入门提示，免得挡住画面里的战斗条。
        context.runOnClient(client -> {
            client.gui.hud.getChat().clearMessages(false /* clearSentHistory */);
            client.options.chatVisibility().set(ChatVisiblity.HIDDEN);
            client.gui.toastManager().clear();
        });
        recording = true;
    }

    private static void trainAndStage(MinecraftServer server) {
        // 服务端：补满真元、学会碎石拳、在正南方放好尸壳。
        ServerPlayer player = player(server);
        player.setGameMode(GameType.SURVIVAL);
        player.teleportTo(0.5, STAND_Y, 0.5);
        player.setYRot(0);
        player.getFoodData().setFoodLevel(FULL_FOOD);
        var fill = DebugQi.newBuilder().setMode(DebugQiMode.FILL_LUMENS).build();
        isTrue(HumanDebugHost.debugQi(player, fill) == FailureCode.FAILURE_CODE_UNSPECIFIED, "补真元失败");
        TechniqueFabric.service().learn(player.getUUID(), CRUSHING);
        Husk husk = EntityTypes.HUSK.create(player.level(), EntitySpawnReason.COMMAND);
        husk.snapTo(0.5, STAND_Y, 0.5 + CLOSE_DISTANCE, 180, 0);
        husk.setNoAi(true /* aiDisabled */);
        husk.setPersistenceRequired();
        husk.addTag("auto_attack_target");
        player.level().addFreshEntity(husk);
    }

    private static ServerPlayer player(MinecraftServer server) {
        // 单人世界只有本人。
        return server.getPlayerList().getPlayers().getFirst();
    }

    private static boolean knows(String technique) {
        // 战斗界面收到的已学列表里有这一式。
        return CombatSlotAccess.snapshot().known().getTechniquesList().stream()
                .anyMatch(entry -> entry.getId().equals(technique));
    }

    private void enterStance(ClientGameTestContext context) {
        // 按 R 进架势，按 J 开自动攻击。
        context.getInput().pressKey(GLFW.GLFW_KEY_R);
        context.waitFor(client -> stance == CombatInput.State.ACTIVE);
        context.waitFor(client -> AutoAttackClient.instance().rules().enabled());
        context.getInput().pressKey(GLFW.GLFW_KEY_J);
        context.waitFor(client -> AutoAttackClient.instance().on());
        tidyScreen(context);
        film(context, "reach", SETTLE_TICKS, client -> false);
    }

    private void castsInReach(ClientGameTestContext context) {
        // 左键一下：服务端用生物选式的算法挑出学会的拳并起手。
        started.clear();
        context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        film(context, "reach", STEP_TICKS, client -> !started.isEmpty());
        isTrue(started.size() == 1 && started.getFirst().startsWith(FIST_NAMESPACE),
                "贴身尸壳应出学会的拳：" + started + " 拒绝：" + rejected);
        film(context, "reach", STEP_TICKS, client -> !CombatPresses.occupied());
        film(context, "reach", COOLDOWN_TICKS, client -> false);
    }

    private void swingsOutOfReach(ClientGameTestContext context, TestSingleplayerContext world) {
        // 尸壳挪到拳够不着的地方：左键只原版挥拳，没有起手。
        world.getServer().runCommand("tp @e[tag=auto_attack_target] 0.5 " + STAND_Y + " " + (0.5 + FAR_DISTANCE));
        film(context, "far", SETTLE_TICKS, client -> false);
        started.clear();
        int before = swings;
        context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        film(context, "far", SWING_WATCH_TICKS, client -> false);
        isTrue(started.isEmpty(), "够不着时不该起手：" + started);
        isTrue(swings > before, "够不着时应原版挥拳");
    }

    private void serverRuleOff(ClientGameTestContext context, TestSingleplayerContext world) {
        // 服主关掉规则：开关自动关，再按 J 也开不起来；左键回到原版挥拳，不起手。
        world.getServer().runCommand("gamerule meridian_auto_attack:auto_attack false");
        context.waitFor(client -> !AutoAttackClient.instance().rules().enabled(), RULES_TICKS);
        context.waitFor(client -> !AutoAttackClient.instance().on());
        world.getServer().runCommand("tp @e[tag=auto_attack_target] 0.5 " + STAND_Y + " " + (0.5 + CLOSE_DISTANCE));
        context.getInput().pressKey(GLFW.GLFW_KEY_J);
        film(context, "off", SETTLE_TICKS, client -> false);
        isTrue(!context.computeOnClient(client -> AutoAttackClient.instance().on()), "服务器关了还能开自动攻击");
        started.clear();
        int before = swings;
        context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        film(context, "off", SWING_WATCH_TICKS, client -> false);
        isTrue(started.isEmpty(), "服务器关了还在起手：" + started);
        isTrue(swings > before, "服务器关了左键应回到原版");
        world.getServer().runCommand("gamerule meridian_auto_attack:auto_attack true");
    }

    private void film(ClientGameTestContext context, String scene, int maxTicks, Predicate<Minecraft> done) {
        // 每两 tick 截一张，直到条件成立或到时；到时不算失败，断言由调用方做。
        for (int waited = 0; waited < maxTicks; waited += FRAME_TICKS) {
            if (context.computeOnClient(done::test)) {
                return;
            }
            context.waitTicks(FRAME_TICKS);
            context.runOnClient(client -> client.gui.toastManager().clear());
            String name = String.format("auto-%s-%05d", scene, frame++);
            context.takeScreenshot(TestScreenshotOptions.of(name).disableCounterPrefix());
        }
    }

    /** 记下服务端确认起手的式和没放出来的式。 */
    private final class Recorder implements TechniqueCastStatusClient.Listener {
        @Override
        public void started(CastStatus status) {
            // 按起手顺序记。
            started.add(status.getTechniqueId());
        }

        @Override
        public void rejected(String technique, TechniqueFailure failure) {
            // 失败原因写进断言信息。
            rejected.add(technique + ":" + failure);
        }
    }
}
