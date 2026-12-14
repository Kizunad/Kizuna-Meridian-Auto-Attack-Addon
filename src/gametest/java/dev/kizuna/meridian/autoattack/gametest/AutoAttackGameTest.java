package dev.kizuna.meridian.autoattack.gametest;

import com.mojang.authlib.GameProfile;
import dev.kizuna.meridian.autoattack.AutoAttackOutcome;
import dev.kizuna.meridian.autoattack.AutoAttackPayloads;
import dev.kizuna.meridian.autoattack.AutoAttackServer;
import dev.kizuna.meridian.human.fabric.HumanDebugHost;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.DebugQi;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.DebugQiMode;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode;
import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.fabric.testing.RecordingConnection;
import dev.kizuna.meridian.technique.fabric.testing.TestPlayers;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;

/**
 * 自动攻击服务端：真实登录的玩家发左键请求，服务端用生物选式的同一个算法挑式。
 * 学了拳的玩家贴着僵尸出招；什么都没学、或者够不着时答「没有」（客户端只挥拳）；服主关掉规则时答「已关闭」；
 * PvP 关着时不许把玩家当目标。
 */
public final class AutoAttackGameTest {
    private static final int TIMEOUT_TICKS = 100;
    private static final int JOIN_READY_TICKS = 2;
    private static final int NAME_ID_LENGTH = 8;
    private static final double CLOSE_DISTANCE = 1.8;
    private static final double FAR_DISTANCE = 10;
    private static final String FIST = "meridian_villager:crushing_fist";
    private static final String FIST_NAMESPACE = "meridian_villager:";
    /** 玩家站在测试结构里的这一点，僵尸放在它正南方。 */
    private static final Vec3 STAND = new Vec3(1.5, 2, 1.5);
    /** Human 登录时要求客户端能收的通道；少了它，开脉这类指令会因发不出身体视图而失败。 */
    private static final List<Identifier> HUMAN_CHANNELS = List.of(Identifier.parse("meridian:body_view"),
            Identifier.parse("meridian:gathering_response"), Identifier.parse("meridian:opening_response"),
            Identifier.parse("meridian_progression:event"), Identifier.parse("kizuna_players_animation:play"),
            Identifier.parse("kizuna_players_animation:stop"));

    @GameTest(maxTicks = TIMEOUT_TICKS)
    public void learnedFistCastsOnAdjacentZombie(GameTestHelper context) {
        // 开脉、补满真元、学会碎石拳，贴身的僵尸应挑出村夫拳里的一式并照常请求施放。
        var fixture = new Fixture(context);
        context.runAfterDelay(JOIN_READY_TICKS, () -> {
            try (fixture) {
                fixture.trained(context);
                LivingEntity zombie = fixture.zombie(context, CLOSE_DISTANCE);
                var result = fixture.request(zombie.getId());
                context.assertTrue(result.decoded() == AutoAttackOutcome.CAST, "贴身僵尸没有挑出式：" + result);
                context.assertTrue(result.techniqueId().startsWith(FIST_NAMESPACE), "挑出的不是学会的拳：" + result);
                zombie.discard();
                context.succeed();
            }
        });
    }

    @GameTest(maxTicks = TIMEOUT_TICKS)
    public void outOfReachMeansSwingOnly(GameTestHelper context) {
        // 学了拳但僵尸在十格外：拳够不着，答「够不着」，客户端只挥拳并提示目标太远，服务端不施放。
        var fixture = new Fixture(context);
        context.runAfterDelay(JOIN_READY_TICKS, () -> {
            try (fixture) {
                fixture.trained(context);
                LivingEntity zombie = fixture.zombie(context, FAR_DISTANCE);
                var result = fixture.request(zombie.getId());
                context.assertTrue(result.decoded() == AutoAttackOutcome.OUT_OF_REACH, "够不着时应答 OUT_OF_REACH、不出招：" + result);
                zombie.discard();
                context.succeed();
            }
        });
    }

    @GameTest(maxTicks = TIMEOUT_TICKS)
    public void untrainedPlayerOnlySwings(GameTestHelper context) {
        // 什么都没学的新人贴着僵尸答「还没学会能打的」：格挡这类守式不算出手，客户端照样挥拳并提示。
        var fixture = new Fixture(context);
        context.runAfterDelay(JOIN_READY_TICKS, () -> {
            try (fixture) {
                LivingEntity zombie = fixture.zombie(context, CLOSE_DISTANCE);
                var result = fixture.request(zombie.getId());
                context.assertTrue(result.decoded() == AutoAttackOutcome.UNLEARNED, "没学攻击式应答 UNLEARNED：" + result);
                zombie.discard();
                context.succeed();
            }
        });
    }

    @GameTest(maxTicks = TIMEOUT_TICKS)
    public void gameRuleOffAnswersDisabled(GameTestHelper context) {
        // 规则关掉的那一刻请求答「已关闭」；同一 tick 内恢复，不影响并行的其他用例。
        var fixture = new Fixture(context);
        context.runAfterDelay(JOIN_READY_TICKS, () -> {
            var rules = context.getLevel().getGameRules();
            try (fixture) {
                LivingEntity zombie = fixture.zombie(context, CLOSE_DISTANCE);
                rules.set(AutoAttackServer.ENABLED, false, context.getLevel().getServer());
                var result = fixture.request(zombie.getId());
                context.assertTrue(result.decoded() == AutoAttackOutcome.DISABLED, "关了规则还在挑式：" + result);
                zombie.discard();
                context.succeed();
            } finally {
                rules.set(AutoAttackServer.ENABLED, true, context.getLevel().getServer());
            }
        });
    }

    @GameTest(maxTicks = TIMEOUT_TICKS)
    public void playerTargetNeedsPvp(GameTestHelper context) {
        // PvP 关着时把另一个玩家当目标：服务端不认这个目标，答「没有」。
        var fixture = new Fixture(context);
        var other = new Fixture(context);
        context.runAfterDelay(JOIN_READY_TICKS, () -> {
            var rules = context.getLevel().getGameRules();
            boolean pvp = rules.get(GameRules.PVP);
            try (fixture; other) {
                fixture.trained(context);
                other.player.snapTo(fixture.player.position().add(0, 0, CLOSE_DISTANCE));
                rules.set(GameRules.PVP, false, context.getLevel().getServer());
                var result = fixture.request(other.player.getId());
                context.assertTrue(result.decoded() == AutoAttackOutcome.NONE, "PvP 关着还对玩家出招：" + result);
                context.succeed();
            } finally {
                rules.set(GameRules.PVP, pvp, context.getLevel().getServer());
            }
        });
    }

    /** 真实登录的玩家，网络输出记在内存里。 */
    private static final class Fixture implements AutoCloseable {
        private final ServerPlayer player;
        private final RecordingConnection connection;
        private int nextRequest = 1;

        Fixture(GameTestHelper context) {
            // 登记 Human 要求的通道和自动攻击的两个下行通道，服务端才会把身体视图、答复和规则发过来。
            var world = context.getLevel();
            UUID id = UUID.randomUUID();
            var profile = new GameProfile(id, "auto_" + id.toString().substring(0, NAME_ID_LENGTH));
            player = new ServerPlayer(world.getServer(), world, profile, ClientInformation.createDefault());
            var channels = new ArrayList<>(HUMAN_CHANNELS);
            channels.add(AutoAttackPayloads.Result.TYPE.id());
            channels.add(AutoAttackPayloads.Rules.TYPE.id());
            connection = new RecordingConnection(channels);
            TestPlayers.logIn(player, connection);
            player.setGameMode(GameType.SURVIVAL);
            player.setNoGravity(true /* noGravity */);
            player.snapTo(context.absoluteVec(STAND));
        }

        void trained(GameTestHelper context) {
            // 指令开全部经脉，调试入口补满真元，再学碎石拳。
            var source = player.createCommandSourceStack().withPermission(LevelBasedPermissionSet.GAMEMASTER);
            int[] opened = {0};
            player.level().getServer().getCommands().performPrefixedCommand(
                    source.withCallback((success, value) -> opened[0] = success ? value : 0),
                    "meridian opening complete all");
            context.assertTrue(opened[0] > 0, "开脉指令失败");
            var fill = DebugQi.newBuilder().setMode(DebugQiMode.FILL_LUMENS).build();
            context.assertTrue(HumanDebugHost.debugQi(player, fill) == FailureCode.FAILURE_CODE_UNSPECIFIED,
                    "补真元失败");
            TechniqueFabric.service().learn(player.getUUID(), FIST);
        }

        LivingEntity zombie(GameTestHelper context, double distance) {
            // 在玩家正前方（朝南）放一只不动的僵尸，玩家面朝它。
            Zombie zombie = EntityTypes.ZOMBIE.create(context.getLevel(), EntitySpawnReason.COMMAND);
            Vec3 position = player.position().add(0, 0, distance);
            zombie.snapTo(position.x, position.y, position.z, 0, 0);
            zombie.setNoAi(true /* aiDisabled */);
            zombie.setNoGravity(true /* noGravity */);
            context.getLevel().addFreshEntity(zombie);
            player.snapTo(player.getX(), player.getY(), player.getZ(), 0, 0);
            return zombie;
        }

        AutoAttackPayloads.Result request(int targetId) {
            // 走正式收包入口，再从记录里取对应编号的答复。
            connection.packets().clear();
            int id = nextRequest++;
            var request = new AutoAttackPayloads.Request(id, targetId, 0, 0);
            player.connection.handleCustomPayload(new ServerboundCustomPayloadPacket(request));
            Optional<AutoAttackPayloads.Result> answer = connection.packets().stream()
                    .filter(ClientboundCustomPayloadPacket.class::isInstance)
                    .map(packet -> ((ClientboundCustomPayloadPacket) packet).payload())
                    .filter(AutoAttackPayloads.Result.class::isInstance)
                    .map(AutoAttackPayloads.Result.class::cast)
                    .filter(result -> result.requestId() == id)
                    .findFirst();
            return answer.orElseThrow(() -> new AssertionError("服务端没有答复自动攻击请求 " + id));
        }

        @Override
        public void close() {
            // 正式断线入口。
            connection.disconnectFromClient();
        }
    }
}
