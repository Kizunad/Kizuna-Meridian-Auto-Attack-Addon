package dev.kizuna.meridian.autoattack;

import io.netty.buffer.ByteBuf;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** 自动攻击的三个网络包：客户端请求、服务端答复、服务端规则。两端在模组初始化时登记一次。 */
public final class AutoAttackPayloads {
    /** 没选到目标。 */
    public static final int NO_TARGET = -1;
    private static final int MAX_TECHNIQUE_ID = 256;

    private AutoAttackPayloads() {
        // 只放包类型。
    }

    /** 客户端按左键：请求编号、目标实体编号和本 tick 的移动方向（同数字键施放的方向语义）。 */
    public record Request(int requestId, int targetEntityId, float moveX, float moveZ)
            implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(id("request"));
        public static final StreamCodec<ByteBuf, Request> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, Request::requestId,
                ByteBufCodecs.VAR_INT, Request::targetEntityId,
                ByteBufCodecs.FLOAT, Request::moveX,
                ByteBufCodecs.FLOAT, Request::moveZ,
                Request::new);

        @Override
        public Type<Request> type() {
            return TYPE;
        }
    }

    /** 服务端答复：对应的请求编号、结果，挑出的式（只有 CAST 时有）。 */
    public record Result(int requestId, int outcome, String techniqueId) implements CustomPacketPayload {
        public static final Type<Result> TYPE = new Type<>(id("result"));
        public static final StreamCodec<ByteBuf, Result> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, Result::requestId,
                ByteBufCodecs.VAR_INT, Result::outcome,
                ByteBufCodecs.stringUtf8(MAX_TECHNIQUE_ID), Result::techniqueId,
                Result::new);

        public static Result of(int requestId, AutoAttackOutcome outcome, String techniqueId) {
            // 结果按枚举序号上网。
            return new Result(requestId, outcome.ordinal(), techniqueId);
        }

        public AutoAttackOutcome decoded() {
            // 不认识的序号按 NONE 处理（只挥拳）。
            var values = AutoAttackOutcome.values();
            if (outcome < 0 || outcome >= values.length) {
                return AutoAttackOutcome.NONE;
            }
            return values[outcome];
        }

        @Override
        public Type<Result> type() {
            return TYPE;
        }
    }

    /** 服务端规则：自动攻击开没开、PvP 开没开（玩家那一档要看它）。 */
    public record Rules(boolean enabled, boolean pvp) implements CustomPacketPayload {
        public static final Type<Rules> TYPE = new Type<>(id("rules"));
        public static final StreamCodec<ByteBuf, Rules> CODEC = StreamCodec.composite(
                ByteBufCodecs.BOOL, Rules::enabled,
                ByteBufCodecs.BOOL, Rules::pvp,
                Rules::new);

        @Override
        public Type<Rules> type() {
            return TYPE;
        }
    }

    static void register() {
        // 一个方向一个登记；主入口在两端都会跑，只在这里登记一次。
        PayloadTypeRegistry.serverboundPlay().register(Request.TYPE, Request.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(Result.TYPE, Result.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(Rules.TYPE, Rules.CODEC);
    }

    private static Identifier id(String path) {
        // 命名空间 meridian_auto_attack。
        return Identifier.fromNamespaceAndPath("meridian_auto_attack", path);
    }
}
