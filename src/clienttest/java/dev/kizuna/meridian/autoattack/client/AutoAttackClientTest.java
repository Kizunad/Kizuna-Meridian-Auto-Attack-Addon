package dev.kizuna.meridian.autoattack.client;

import static org.apache.commons.lang3.Validate.isTrue;

import com.mojang.blaze3d.platform.InputConstants;
import dev.kizuna.inventoryui.client.AutoAttackWindowProbe;
import dev.kizuna.meridian.autoattack.AutoAttackPayloads;
import dev.kizuna.meridian.autoattack.AutoAttackServer;
import dev.kizuna.meridian.autoattack.AutoAttackSettings;
import dev.kizuna.meridian.autoattack.AutoAttackSettingsFile;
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
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.monster.zombie.Husk;
import net.minecraft.world.entity.player.ChatVisiblity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.gamerules.GameRule;
import net.minecraft.world.level.gamerules.GameRules;
import org.lwjgl.glfw.GLFW;

/**
 * 真客户端验收自动攻击：按 R 进架势、按 J 开自动攻击、点左键，全部从 GLFW 回调进来。
 * 尸壳贴身时服务端挑出学会的拳并起手；尸壳远在拳够不着处时只原版挥拳、没有任何起手；
 * 第一人称出手时视角不动，越肩时人物转向目标；连招窗口里的设置页逐项点过并核对文件；
 * 服主关掉规则后开关自动关、再按 J 也开不起来，左键回到原版。过程每两 tick 截一张图，供拼审片 mp4。
 * 目标用尸壳而不是僵尸：僵尸正午会着火，火焰把整个画面挡住。
 */
public final class AutoAttackClientTest implements FabricClientGameTest {
    private static final String CRUSHING = "meridian_villager:crushing_fist";
    /** 双臂抬到脸前的守式：第一人称里一定看得见手臂，拿来证明第一人称身体确实在画。 */
    private static final String GUARD = "meridian_basic_techniques:guard";
    private static final String FIST_NAMESPACE = "meridian_villager:";
    private static final double STAND_Y = 65;
    /** 石头地面的高度，人物实际站在这里；尸壳不受重力，放在哪就浮在哪。 */
    private static final double FLOOR_Y = 64;
    private static final double CLOSE_DISTANCE = 1.8;
    private static final double FAR_DISTANCE = 9;
    /** 偏在准星右边几度：要转身才对得准，又在选目标的三十度以内。 */
    private static final double SIDE_DEGREES = 15;
    /** 传给 castFirstPerson 表示点左键，不是按某个键。 */
    private static final int LEFT_CLICK = GLFW.GLFW_KEY_UNKNOWN;
    private static final String TOGGLE_KEY = "key.meridian_auto_attack.toggle";
    private static final int REBOUND_KEY = GLFW.GLFW_KEY_Y;
    private static final String FEATURE = "meridian_combo:combos";
    private static final String PAGE_TAB = "combo-tab-1";
    private static final int SETTLE_TICKS = 10;
    private static final int FRAME_TICKS = 2;
    private static final int STEP_TICKS = 120;
    private static final int COOLDOWN_TICKS = 40;
    /** 等同一式的冷却一定过去。 */
    private static final int LONG_COOLDOWN_TICKS = 110;
    /** 远处那一下：答复回来、挥完拳，这段时间里不该有任何起手。 */
    private static final int SWING_WATCH_TICKS = 30;
    private static final int RULES_TICKS = 60;
    private static final int FULL_FOOD = 20;
    /** 低头看自己的俯角（度）。 */
    private static final int LOOK_DOWN = 40;
    /** 碎石拳从起手到收招的长度再多一点。 */
    private static final int CAST_FILM_TICKS = 40;
    private final List<String> started = Collections.synchronizedList(new ArrayList<>());
    private final List<String> rejected = Collections.synchronizedList(new ArrayList<>());
    private CombatInput.State stance = CombatInput.State.OUTSIDE;
    private int swings;
    private boolean swingingLastTick;
    private int frame;
    private float startYaw;
    private float startPitch;
    private float turned;
    /** 布置完场景后置位，测试用机位 mixin 据此换成侧前方机位。 */
    private static volatile boolean recording;

    @Override
    public void runTest(ClientGameTestContext context) {
        // 一个世界里依次验收：够得着出招、第一人称不转视角、越肩转向、设置页、够不着只挥拳、服主关掉。
        if (Boolean.getBoolean("meridian.autoAttackHoldOnly")) {
            return;
        }
        TechniqueCastStatusClient.addListener(new Recorder());
        CombatStanceEvents.CHANGED.register(state -> stance = state);
        ClientTickEvents.END_CLIENT_TICK.register(this::countSwing);
        ClientTickEvents.END_CLIENT_TICK.register(this::measureTurn);
        try (var world = context.worldBuilder().create()) {
            prepare(context, world);
            enterStance(context);
            castsInReach(context);
            firstPersonKeepsView(context, world);
            shoulderTurnsToTarget(context);
            pointBlankStillCounts(context, world);
            firstPersonMatchesManual(context, world);
            settingsPage(context, world);
            swingsOutOfReach(context, world);
            serverRuleOff(context, world);
            firstPersonGuard(context, world);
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
        fillQi(player);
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

    private void firstPersonKeepsView(ClientGameTestContext context, TestSingleplayerContext world) {
        // 第一人称：尸壳在准星右边十五度，出拳前后视角一点都不动，拳朝准星方向出。
        recording = false;
        world.getServer().runCommand(String.format("tp @e[tag=auto_attack_target] %.3f %.1f %.3f",
                0.5 - CLOSE_DISTANCE * Math.sin(Math.toRadians(SIDE_DEGREES)), STAND_Y,
                0.5 + CLOSE_DISTANCE * Math.cos(Math.toRadians(SIDE_DEGREES))));
        context.waitTicks(LONG_COOLDOWN_TICKS);
        isTrue(context.computeOnClient(client -> client.options.getCameraType().isFirstPerson()), "此时应是第一人称");
        float turned = attackAndMeasureTurn(context, "first");
        isTrue(turned == 0, "第一人称不该动玩家的视角，却转了 " + turned + " 度");
    }

    private void shoulderTurnsToTarget(ClientGameTestContext context) {
        // 越肩：同一个位置，人物先转向尸壳再出拳；完了切回第一人称。
        context.getInput().pressKey(GLFW.GLFW_KEY_V);
        context.waitFor(client -> !client.options.getCameraType().isFirstPerson());
        context.waitTicks(LONG_COOLDOWN_TICKS);
        float turned = attackAndMeasureTurn(context, "shoulder");
        isTrue(turned > SIDE_DEGREES / 2, "越肩视角应转向目标，只转了 " + turned + " 度");
        context.getInput().pressKey(GLFW.GLFW_KEY_V);
        context.waitFor(client -> client.options.getCameraType().isFirstPerson());
    }

    private void pointBlankStillCounts(ClientGameTestContext context, TestSingleplayerContext world) {
        // 贴脸、尸壳高出一格：身体中心偏出准星三十多度，准星贴着它的身侧擦过，仍要选得到并出拳。
        recording = false;
        world.getServer().runCommand("tp @e[tag=auto_attack_target] 0.5 " + STAND_Y + " 2.3");
        world.getServer().runCommand("tp @p 0.185 " + FLOOR_Y + " 1.55 0 0");
        context.getInput().lookAt(0, 0);
        context.waitTicks(LONG_COOLDOWN_TICKS);
        started.clear();
        context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        film(context, "blank", STEP_TICKS, client -> !started.isEmpty());
        isTrue(started.equals(List.of(CRUSHING)), "贴脸的尸壳没选到：" + started + " 拒绝：" + rejected);
    }

    private void firstPersonMatchesManual(ClientGameTestContext context, TestSingleplayerContext world) {
        // 第一人称，尸壳在正前方：同一式先按数字键出、再由自动攻击出，平视和低头各一遍，从起手那一刻开始截图，两组逐张对得上。
        recording = false;
        world.getServer().runCommand("tp @e[tag=auto_attack_target] 0.5 " + FLOOR_Y + " " + (0.5 + CLOSE_DISTANCE));
        context.getInput().pressKey(GLFW.GLFW_KEY_J);
        context.waitFor(client -> !AutoAttackClient.instance().on());
        isTrue(context.computeOnClient(client -> CombatSlotAccess.set(1, CRUSHING)).status()
                != CombatSlotAccess.Status.REJECTED, "碎石拳没放进一号槽");
        castFirstPerson(context, world, "fp-manual-level", 0, GLFW.GLFW_KEY_1);
        castFirstPerson(context, world, "fp-manual-down", LOOK_DOWN, GLFW.GLFW_KEY_1);
        context.getInput().pressKey(GLFW.GLFW_KEY_J);
        context.waitFor(client -> AutoAttackClient.instance().on());
        castFirstPerson(context, world, "fp-auto-level", 0, LEFT_CLICK);
        castFirstPerson(context, world, "fp-auto-down", LOOK_DOWN, LEFT_CLICK);
        context.getInput().lookAt(0, 0);
    }

    private void castFirstPerson(ClientGameTestContext context, TestSingleplayerContext world, String scene,
                                 int pitch, int key) {
        // 等冷却、补真元，按数字键或左键出一式；两种触发出的必须都是碎石拳。
        // 碎石拳每次往前冲一步，先站回原位，几组画面才对得上。
        world.getServer().runOnServer(server -> fillQi(player(server)));
        world.getServer().runCommand("tp @p 0.5 " + FLOOR_Y + " 0.5 0 " + pitch);
        context.getInput().lookAt(0, pitch);
        context.waitTicks(LONG_COOLDOWN_TICKS);
        isTrue(context.computeOnClient(client -> client.options.getCameraType().isFirstPerson()), "此时应是第一人称");
        started.clear();
        if (key == LEFT_CLICK) {
            context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        } else {
            context.getInput().pressKey(key);
        }
        for (int waited = 0; waited < STEP_TICKS && started.isEmpty(); waited++) {
            context.waitTick();
        }
        isTrue(started.equals(List.of(CRUSHING)), scene + " 应出碎石拳：" + started + " 拒绝：" + rejected);
        film(context, scene, CAST_FILM_TICKS, client -> false);
    }

    private void firstPersonGuard(ClientGameTestContext context, TestSingleplayerContext world) {
        // 对照：第一人称按住格挡键，双臂抬到脸前。
        recording = false;
        world.getServer().runOnServer(server -> {
            fillQi(player(server));
            TechniqueFabric.service().learn(player(server).getUUID(), GUARD);
        });
        context.waitFor(client -> knows(GUARD));
        context.getInput().lookAt(0, 0);
        context.waitTicks(LONG_COOLDOWN_TICKS);
        context.getInput().holdKey(GLFW.GLFW_KEY_G);
        film(context, "fp-guard-level", CAST_FILM_TICKS, client -> false);
        context.getInput().releaseKey(GLFW.GLFW_KEY_G);
    }

    private static void fillQi(ServerPlayer player) {
        // 连出几式前补满真元。
        var fill = DebugQi.newBuilder().setMode(DebugQiMode.FILL_LUMENS).build();
        isTrue(HumanDebugHost.debugQi(player, fill) == FailureCode.FAILURE_CODE_UNSPECIFIED, "补真元失败");
    }

    private float attackAndMeasureTurn(ClientGameTestContext context, String scene) {
        // 点一下左键，等起手再多看一会儿，返回这段时间里视角偏离开头最多几度（左右加上下）。
        started.clear();
        context.runOnClient(client -> {
            startYaw = client.player.getYRot();
            startPitch = client.player.getXRot();
            turned = 0;
        });
        film(context, scene, SETTLE_TICKS, client -> false);
        context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        film(context, scene, STEP_TICKS, client -> !started.isEmpty());
        isTrue(started.size() == 1 && started.getFirst().startsWith(FIST_NAMESPACE),
                "侧前方的尸壳也应出拳：" + started + " 拒绝：" + rejected);
        film(context, scene, SWING_WATCH_TICKS, client -> false);
        return context.computeOnClient(client -> turned);
    }

    private void measureTurn(Minecraft client) {
        // 每 tick 记一次最大偏离。
        if (client.player != null) {
            turned = Math.max(turned, Math.abs(client.player.getYRot() - startYaw)
                    + Math.abs(client.player.getXRot() - startPitch));
        }
    }

    private void settingsPage(ClientGameTestContext context, TestSingleplayerContext world) {
        // 连招窗口的「自动攻击」页：开关和按键同一个状态；去掉敌对生物、关掉挥拳后左键打不到尸壳也不挥拳；设置写进文件。
        var mouse = new PanelDriver(context);
        try {
            openPage(context, mouse);
            isTrue(checked(context, "auto-toggle"), "按键开着，页面上应是勾上的");
            mouse.click("auto-toggle", "开关和按键 J 是同一个：点一下关掉");
            isTrue(!context.computeOnClient(client -> AutoAttackClient.instance().on()), "页面上没关掉");
            mouse.click("auto-hostile", "去掉「敌对生物」");
            mouse.click("auto-swing", "关掉普通挥拳");
            isTrue(!checked(context, "auto-hostile") && !checked(context, "auto-swing"), "勾选没去掉");
            context.runOnClient(client -> client.gui.setScreen(null));
            nothingHappens(context);
            verifySaved(context);
            openPage(context, mouse);
            isTrue(checked(context, "auto-toggle"), "用按键打开后页面上应勾上");
            mouse.click("auto-hostile", "重新勾上「敌对生物」");
            mouse.click("auto-swing", "重新打开普通挥拳");
            isTrue(context.computeOnClient(client -> AutoAttackClient.instance().settings())
                    .equals(AutoAttackSettings.DEFAULT), "没恢复成缺省设置");
            serverLimits(context, world, mouse);
            context.runOnClient(client -> client.gui.setScreen(null));
            rebound(context, mouse);
        } finally {
            mouse.write();
        }
        world.getServer().runCommand("tp @e[tag=auto_attack_target] 0.5 " + STAND_Y + " " + (0.5 + CLOSE_DISTANCE));
        context.getInput().lookAt(0, 0);
        context.getInput().pressKey(GLFW.GLFW_KEY_J);
        context.waitFor(client -> AutoAttackClient.instance().on());
        context.waitTicks(LONG_COOLDOWN_TICKS);
        recording = true;
    }

    private static void rebound(ClientGameTestContext context, PanelDriver mouse) {
        // 开关改绑到 Y：页面上「快捷键：」跟着变，新键管用；看完绑回 J。
        bind(context, REBOUND_KEY);
        openPage(context, mouse);
        mouse.hover("auto-toggle");
        mouse.shot("开关键改绑到 Y 以后，「快捷键：」跟着变");
        isTrue(context.computeOnClient(client -> AutoAttackClient.instance().toggleKeyName().getString())
                .equals("Y"), "页面上的按键名没跟着改");
        context.runOnClient(client -> client.gui.setScreen(null));
        context.waitTicks(SETTLE_TICKS);
        context.getInput().pressKey(REBOUND_KEY);
        context.waitFor(client -> AutoAttackClient.instance().on());
        context.getInput().pressKey(REBOUND_KEY);
        context.waitFor(client -> !AutoAttackClient.instance().on());
        bind(context, GLFW.GLFW_KEY_J);
    }

    private static void bind(ClientGameTestContext context, int key) {
        // 和按键设置界面改绑是同一步：换键再重建按键表。
        context.runOnClient(client -> {
            KeyMapping.get(TOGGLE_KEY).setKey(InputConstants.Type.KEYSYM.getOrCreate(key));
            KeyMapping.resetMapping();
        });
    }

    private void nothingHappens(ClientGameTestContext context) {
        // 敌对生物没勾、挥拳也关了：按 J 打开后点左键，既不起手也不挥拳。
        context.waitTicks(SETTLE_TICKS);
        context.getInput().pressKey(GLFW.GLFW_KEY_J);
        context.waitFor(client -> AutoAttackClient.instance().on());
        context.waitTicks(LONG_COOLDOWN_TICKS);
        started.clear();
        int before = swings;
        context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        context.waitTicks(SWING_WATCH_TICKS);
        isTrue(started.isEmpty() && swings == before, "没勾敌对生物、关了挥拳，左键却有动作：" + started);
    }

    private static void verifySaved(ClientGameTestContext context) {
        // 重读正式配置文件，和内存里的一致。
        var path = FabricLoader.getInstance().getConfigDir().resolve("kizuna-meridian-auto-attack.json");
        var current = context.computeOnClient(client -> AutoAttackClient.instance().settings());
        try {
            isTrue(new AutoAttackSettingsFile(path).load().equals(current), "设置没写进文件");
        } catch (IOException failure) {
            throw new AssertionError("设置文件读不回来", failure);
        }
    }

    private static void serverLimits(ClientGameTestContext context, TestSingleplayerContext world,
                                     PanelDriver mouse) {
        // 服务器关掉 PvP：玩家一项灰掉、点不动；服务器关掉自动攻击：开关灰掉。看完都恢复。
        rule(world, GameRules.PVP, false);
        context.waitFor(client -> !AutoAttackClient.instance().rules().pvp(), RULES_TICKS);
        context.waitTicks(SETTLE_TICKS);
        mouse.click("auto-player", "服务器关了 PvP：「玩家」灰掉，点了没反应");
        isTrue(context.computeOnClient(client -> !PanelDriver.button("auto-player").enabled()), "玩家一项没灰掉");
        isTrue(context.computeOnClient(client -> AutoAttackClient.instance().settings())
                .equals(AutoAttackSettings.DEFAULT), "灰掉的选项被点动了");
        rule(world, AutoAttackServer.ENABLED, false);
        context.waitFor(client -> !AutoAttackClient.instance().rules().enabled(), RULES_TICKS);
        context.waitTicks(SETTLE_TICKS);
        mouse.hover("auto-toggle");
        mouse.shot("服务器关了自动攻击：开关灰掉，下面写明原因");
        isTrue(context.computeOnClient(client -> !PanelDriver.button("auto-toggle").enabled()), "开关没灰掉");
        rule(world, GameRules.PVP, true);
        rule(world, AutoAttackServer.ENABLED, true);
        context.waitFor(client -> AutoAttackClient.instance().rules().equals(
                new AutoAttackPayloads.Rules(true, true)), RULES_TICKS);
    }

    private static void rule(TestSingleplayerContext world, GameRule<Boolean> rule, boolean value) {
        // 直接改服务端规则。
        world.getServer().runOnServer(server -> server.overworld().getGameRules().set(rule, value, server));
    }

    private static void openPage(ClientGameTestContext context, PanelDriver mouse) {
        // 按 E 打开背包；窗口没开着就点入口列的「连招」，再点「自动攻击」页签。
        context.getInput().pressKey(options -> options.keyInventory);
        context.waitFor(client -> AutoAttackWindowProbe.entry(FEATURE).isPresent());
        context.waitTicks(SETTLE_TICKS);
        if (!context.computeOnClient(client -> PanelDriver.present(PAGE_TAB))) {
            var cell = context.computeOnClient(client -> AutoAttackWindowProbe.entry(FEATURE).orElseThrow());
            mouse.move(new PanelDriver.Point(cell.x() + cell.width() / 2.0, cell.y() + cell.height() / 2.0));
            mouse.shot("按 E 打开背包，点左侧入口列的「连招」");
            context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
            context.waitFor(client -> PanelDriver.present(PAGE_TAB));
            context.waitTicks(SETTLE_TICKS);
        }
        mouse.click(PAGE_TAB, "点「自动攻击」页签");
        context.waitFor(client -> PanelDriver.present("auto-toggle"));
    }

    private static boolean checked(ClientGameTestContext context, String id) {
        // 勾选框现在勾没勾。
        return context.computeOnClient(client -> PanelDriver.button(id).checked());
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
