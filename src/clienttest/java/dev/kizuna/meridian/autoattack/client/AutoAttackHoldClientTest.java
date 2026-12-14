package dev.kizuna.meridian.autoattack.client;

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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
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
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.monster.zombie.Husk;
import net.minecraft.world.level.GameType;
import org.lwjgl.glfw.GLFW;

/**
 * 左键「点一下」和「按住」两条路都从 GLFW 回调进（Fabric 测试输入调 MouseHandler.onButton，和真鼠标同一入口），
 * 不直接调自动攻击自己的处理函数。战斗界面读「按住」用的是 GLFW 硬件状态，测试输入改不了它，
 * 由只在测试里装的 HoldTestPhysicalDown 改读回调记下的状态。贴身一只尸壳，依次：
 * 架势外开着自动攻击点左键要提示进架势；架势内什么攻击式都没学（新角色只有守式）点左键不出招、提示还没学会；
 * 学会几式拳后点一下出 1 式，按住 5 秒至少出 2 式，松开后不再出。之后目标换成不动的村民、不动的僵尸（对照）
 * 各按住 5 秒，都应至少出 2 式；六格外的村民点一下不出招、提示目标太远；最后放一只照常走动的村民，只记录（挨打会逃）。结果写进 ../auto-hold-results.txt 供排查。
 */
public final class AutoAttackHoldClientTest implements FabricClientGameTest {
    /** 几式贴身能出的拳：同一式有冷却，只学一式按住时第二下必然轮不到。 */
    private static final List<String> FISTS = List.of("meridian_villager:crushing_fist",
            "meridian_villager:golem_lift", "meridian_villager:shoulder_throw", "meridian_villager:inch_power");
    private static final double STAND_Y = 65;
    private static final double CLOSE_DISTANCE = 1.8;
    /** 拳最远 2.5 米，六格外一式都够不着。 */
    private static final double FAR_DISTANCE = 6;
    private static final int SETTLE_TICKS = 10;
    private static final int CLICK_WATCH_TICKS = 80;
    /**
     * 按住 5 秒。崩拳起手 1 秒、收势 2 秒，一式就占 3 秒；接撩天最早在第 2 秒（连招窗口收势过半），
     * 所以按 2 秒只够出 1 式，按 5 秒应出 2 式。
     */
    private static final int HOLD_TICKS = 100;
    /** 松开后再看这么久：最后一式的答复和起手可能还在路上，之后不该再有新起手。 */
    private static final int AFTER_RELEASE_TICKS = 60;
    private static final int COOLDOWN_TICKS = 120;
    private static final int FULL_FOOD = 20;
    private static final String OUTSIDE_HINT = "message.meridian_auto_attack.outside_stance";
    private static final String UNLEARNED_HINT = "message.meridian_auto_attack.unlearned";
    private static final String OUT_OF_REACH_HINT = "message.meridian_auto_attack.out_of_reach";
    private final List<String> started = Collections.synchronizedList(new ArrayList<>());
    private final List<String> rejected = Collections.synchronizedList(new ArrayList<>());
    private final StringBuilder report = new StringBuilder();
    private CombatInput.State stance = CombatInput.State.OUTSIDE;
    private int swings;
    private boolean swingingLastTick;

    @Override
    public void runTest(ClientGameTestContext context) {
        TechniqueCastStatusClient.addListener(new Recorder());
        CombatStanceEvents.CHANGED.register(state -> stance = state);
        ClientTickEvents.END_CLIENT_TICK.register(this::countSwing);
        List<String> failures = new ArrayList<>();
        boolean finished = false;
        try (var world = context.worldBuilder().create()) {
            prepare(context, world);
            context.waitFor(client -> AutoAttackClient.instance().rules().enabled());
            context.getInput().pressKey(GLFW.GLFW_KEY_J);
            context.waitFor(client -> AutoAttackClient.instance().on());
            context.waitTicks(SETTLE_TICKS);
            outsideStance(context, failures);
            context.getInput().pressKey(GLFW.GLFW_KEY_R);
            context.waitFor(client -> stance == CombatInput.State.ACTIVE);
            context.waitTicks(SETTLE_TICKS);
            unlearned(context, world, failures);
            world.getServer().runOnServer(server -> FISTS.forEach(fist ->
                    TechniqueFabric.service().learn(server.getPlayerList().getPlayers().getFirst().getUUID(), fist)));
            context.waitFor(client -> CombatSlotAccess.snapshot().known().getTechniquesList().stream()
                    .anyMatch(entry -> entry.getId().equals(FISTS.getFirst())));
            context.waitTicks(SETTLE_TICKS);
            click(context, world, failures);
            hold(context, world, failures);
            context.waitTicks(COOLDOWN_TICKS);
            target(context, world, failures, EntityTypes.VILLAGER, "villager", true, "村民（不动）");
            target(context, world, failures, EntityTypes.ZOMBIE, "zombie", true, "僵尸（不动，对照）");
            outOfReach(context, world, failures);
            target(context, world, failures, EntityTypes.VILLAGER, "villager", false, "村民（照常走动、挨打会逃）");
            finished = true;
        } finally {
            write(failures, finished);
        }
        if (!failures.isEmpty()) {
            throw new AssertionError("左键点按/按住：" + String.join("；", failures));
        }
    }

    private void outsideStance(ClientGameTestContext context, List<String> failures) {
        // 自动攻击开着、人在架势外：左键归原版，动作栏提示要先进架势。
        reset();
        context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        context.waitTicks(SETTLE_TICKS);
        String hint = hintKey(context);
        context.takeScreenshot(TestScreenshotOptions.of("auto-hold-outside-stance"));
        line("架势外点一下（提示 " + hint + "）", failures, started.isEmpty() && OUTSIDE_HINT.equals(hint),
                "不出招、提示进架势");
    }

    private void unlearned(ClientGameTestContext context, TestSingleplayerContext world, List<String> failures) {
        // 新角色只会守式：架势内点左键不出招、照原版挥拳，动作栏说明还没学会攻击类招式。
        refill(world);
        reset();
        context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        context.waitTicks(CLICK_WATCH_TICKS / 2);
        String hint = hintKey(context);
        context.takeScreenshot(TestScreenshotOptions.of("auto-hold-unlearned"));
        line("没学攻击式点一下（提示 " + hint + "）", failures,
                started.isEmpty() && UNLEARNED_HINT.equals(hint), "不出招、提示还没学会");
    }

    private static String hintKey(ClientGameTestContext context) {
        // 自动攻击最近一次动作栏提示的键；主线没有这个读取口时记「无」。
        return context.computeOnClient(client -> {
            try {
                var method = AutoAttackClient.class.getDeclaredMethod("lastHint");
                method.setAccessible(true);
                Object hint = method.invoke(AutoAttackClient.instance());
                if (hint instanceof net.minecraft.network.chat.Component component
                        && component.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents
                        translatable) {
                    return translatable.getKey();
                }
                return "无";
            } catch (ReflectiveOperationException missing) {
                return "无";
            }
        });
    }

    private void click(ClientGameTestContext context, TestSingleplayerContext world, List<String> failures) {
        // 点一下：出且只出 1 式。
        refill(world);
        reset();
        context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        context.waitTicks(CLICK_WATCH_TICKS);
        context.takeScreenshot(TestScreenshotOptions.of("auto-hold-click"));
        line("点一下", failures, started.size() == 1, "应出 1 式");
        context.waitTicks(COOLDOWN_TICKS);
    }

    private void hold(ClientGameTestContext context, TestSingleplayerContext world, List<String> failures) {
        // 按住 5 秒：至少出 2 式；松开后不再起新的。
        refill(world);
        reset();
        context.getInput().holdMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        context.waitTicks(HOLD_TICKS / 2);
        context.takeScreenshot(TestScreenshotOptions.of("auto-hold-holding"));
        context.waitTicks(HOLD_TICKS - HOLD_TICKS / 2);
        context.getInput().releaseMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        int whileHeld = started.size();
        context.waitTicks(AFTER_RELEASE_TICKS);
        int afterRelease = started.size();
        report.append("按住期间起手 ").append(whileHeld).append("，松开后共 ").append(afterRelease).append('\n');
        line("按住 5 秒", failures, whileHeld >= 2, "按住期间应至少出 2 式");
        context.waitTicks(AFTER_RELEASE_TICKS);
        if (started.size() > afterRelease + 1) {
            failures.add("松开后还在出式：" + started);
        }
    }

    private void target(ClientGameTestContext context, TestSingleplayerContext world, List<String> failures,
                        EntityType<? extends Mob> type, String shot, boolean still, String name) {
        // 换一只目标贴身放好，按住 5 秒：记下状态行选中的目标、起手数和松开时目标离多远。
        // 不动的村民和僵尸应和尸壳一样至少出 2 式；会逃的村民只记录，挨了第一下跑出拳的够距后应改成原版挥拳。
        world.getServer().runCommand("kill @e[type=!player]");
        world.getServer().runOnServer(server -> place(server, type, still, CLOSE_DISTANCE));
        context.waitTicks(SETTLE_TICKS);
        refill(world);
        reset();
        context.getInput().holdMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        context.waitTicks(HOLD_TICKS / 2);
        String chosen = context.computeOnClient(AutoAttackHoldClientTest::chosenTarget);
        context.takeScreenshot(TestScreenshotOptions.of("auto-hold-" + shot + (still ? "-still" : "-roaming")));
        context.waitTicks(HOLD_TICKS - HOLD_TICKS / 2);
        context.getInput().releaseMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        double distance = world.getServer().computeOnServer(AutoAttackHoldClientTest::targetDistance);
        context.waitTicks(AFTER_RELEASE_TICKS);
        String scene = "按住 5 秒对" + name + "（选中「" + chosen + "」，松开时相距 "
                + String.format("%.2f", distance) + " 格）";
        if (still) {
            line(scene, failures, started.size() >= 2, "应至少出 2 式");
        } else {
            report.append("记录 ").append(scene).append(" 起手 ").append(started).append(" 拒绝 ").append(rejected)
                    .append(" 原版挥拳 ").append(swings).append('\n');
        }
        context.waitTicks(COOLDOWN_TICKS);
    }

    private void outOfReach(ClientGameTestContext context, TestSingleplayerContext world, List<String> failures) {
        // 不动的村民放到六格外：拳够不着，点一下不出招、照原版挥拳，动作栏提示目标太远。
        world.getServer().runCommand("kill @e[type=!player]");
        world.getServer().runOnServer(server -> place(server, EntityTypes.VILLAGER, true, FAR_DISTANCE));
        context.waitTicks(SETTLE_TICKS);
        refill(world);
        reset();
        context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        context.waitTicks(CLICK_WATCH_TICKS / 2);
        String hint = hintKey(context);
        String chosen = context.computeOnClient(AutoAttackHoldClientTest::chosenTarget);
        context.takeScreenshot(TestScreenshotOptions.of("auto-hold-villager-far"));
        line("六格外的村民点一下（选中「" + chosen + "」，提示 " + hint + "）", failures,
                started.isEmpty() && OUT_OF_REACH_HINT.equals(hint), "不出招、提示目标太远");
        context.waitTicks(COOLDOWN_TICKS);
    }

    private static String chosenTarget(Minecraft client) {
        // 自动攻击状态行后面跟的目标名；读不到记「无」。
        try {
            var field = AutoAttackClient.class.getDeclaredField("lastTarget");
            field.setAccessible(true);
            Object value = field.get(AutoAttackClient.instance());
            if (value instanceof String text && !text.isEmpty()) {
                return text;
            }
            return "无";
        } catch (ReflectiveOperationException missing) {
            return "无";
        }
    }

    private static void place(MinecraftServer server, EntityType<? extends Mob> type, boolean still, double ahead) {
        // 在玩家正前方贴身放一只；不动的关掉 AI、不受伤，会走的照常。
        ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
        player.teleportTo(0.5, STAND_Y, 0.5);
        Mob mob = type.create(player.level(), EntitySpawnReason.COMMAND);
        mob.snapTo(0.5, STAND_Y, 0.5 + ahead, 180, 0);
        mob.setNoAi(still);
        mob.setInvulnerable(still);
        mob.setPersistenceRequired();
        player.level().addFreshEntity(mob);
    }

    private static double targetDistance(MinecraftServer server) {
        // 玩家到最近一只非玩家生物的距离；目标死了或没有时记 -1。
        ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
        return player.level().getEntitiesOfClass(Mob.class, player.getBoundingBox().inflate(32)).stream()
                .filter(Mob::isAlive)
                .mapToDouble(player::distanceTo)
                .min()
                .orElse(-1);
    }

    private void line(String scene, List<String> failures, boolean ok, String expectation) {
        // 记一行：起手、拒绝、原版挥拳次数。
        String text = scene + " 起手 " + started + " 拒绝 " + rejected + " 原版挥拳 " + swings;
        report.append(ok ? "OK " : "FAIL ").append(text).append('\n');
        if (!ok) {
            failures.add(scene + expectation + "：" + text);
        }
    }

    private void reset() {
        started.clear();
        rejected.clear();
        swings = 0;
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
        // 平地、正午；开脉补元（先不学拳）；正前方放一只不动的尸壳。
        world.getConnection().waitForChunksRender();
        var server = world.getServer();
        server.runCommand("fill -12 64 -12 12 70 12 air");
        server.runCommand("fill -12 63 -12 12 63 12 stone");
        server.runCommand("time set noon");
        server.runCommand("weather clear");
        server.runCommand("gamerule spawn_mobs false");
        server.runCommand("meridian opening complete @a all");
        server.runOnServer(AutoAttackHoldClientTest::stage);
        context.runOnClient(client -> client.options.setCameraType(CameraType.THIRD_PERSON_BACK));
        context.getInput().lookAt(0, 0);
        context.waitTicks(SETTLE_TICKS);
        context.runOnClient(client -> client.gui.toastManager().clear());
    }

    private static void stage(MinecraftServer server) {
        ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
        player.setGameMode(GameType.SURVIVAL);
        player.teleportTo(0.5, STAND_Y, 0.5);
        player.setYRot(0);
        player.getFoodData().setFoodLevel(FULL_FOOD);
        fill(player);
        Husk husk = EntityTypes.HUSK.create(player.level(), EntitySpawnReason.COMMAND);
        husk.snapTo(0.5, STAND_Y, 0.5 + CLOSE_DISTANCE, 180, 0);
        husk.setNoAi(true /* aiDisabled */);
        husk.setInvulnerable(true);
        husk.setPersistenceRequired();
        player.level().addFreshEntity(husk);
    }

    private static void refill(TestSingleplayerContext world) {
        world.getServer().runOnServer(server -> fill(server.getPlayerList().getPlayers().getFirst()));
    }

    private static void fill(ServerPlayer player) {
        var fill = DebugQi.newBuilder().setMode(DebugQiMode.FILL_LUMENS).build();
        if (HumanDebugHost.debugQi(player, fill) != FailureCode.FAILURE_CODE_UNSPECIFIED) {
            throw new AssertionError("补真元失败");
        }
    }

    private void write(List<String> failures, boolean finished) {
        // 中途抛异常（没跑完）也算没过，免得结果文件留一个 success=true 误导排查。
        report.append(finished && failures.isEmpty() ? "success=true\n" : "success=false\n");
        if (!finished) {
            report.append("中途异常，没跑完；看客户端日志\n");
        }
        try {
            Files.writeString(Path.of("..", "auto-hold-results.txt"), report.toString(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // 结果文件只是排查用，写不上不影响断言。
        }
    }

    /** 记下服务端确认起手的式和没放出来的式。 */
    private final class Recorder implements TechniqueCastStatusClient.Listener {
        @Override
        public void started(CastStatus status) {
            started.add(status.getTechniqueId());
        }

        @Override
        public void rejected(String technique, TechniqueFailure failure) {
            rejected.add(technique + ":" + failure);
        }
    }
}
