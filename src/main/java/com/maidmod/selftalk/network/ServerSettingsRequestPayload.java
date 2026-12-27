package com.maidmod.selftalk.network;

import com.maidmod.selftalk.MaidSelfTalkMod;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/**
 * C2S：请求当前服务器及世界的完整设置快照。
 * <p>
 * 开头为非空 sessionId（UUID）与正 seq（VarLong），回包原样带回；
 * 不接收玩家身份、权限、女仆 UUID、配置路径、默认值或注册状态。
 */
public final class ServerSettingsRequestPayload implements CustomPacketPayload {

    private final UUID sessionId;
    private final long seq;
    private final boolean valid;

    public ServerSettingsRequestPayload(UUID sessionId, long seq) {
        this(sessionId, seq, sessionId != null && seq > 0);
    }

    private ServerSettingsRequestPayload(UUID sessionId, long seq, boolean valid) {
        this.sessionId = sessionId;
        this.seq = seq;
        this.valid = valid;
    }

    public UUID getSessionId() {
        return sessionId;
    }

    public long getSeq() {
        return seq;
    }

    public boolean isValid() {
        return valid;
    }

    public static final Type<ServerSettingsRequestPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(MaidSelfTalkMod.MODID,
                    "server_settings_request"));

    public static final StreamCodec<FriendlyByteBuf, ServerSettingsRequestPayload> STREAM_CODEC =
            StreamCodec.of(
                    (buf, payload) -> {
                        buf.writeUUID(payload.sessionId);
                        buf.writeVarLong(payload.seq);
                    },
                    ServerSettingsRequestPayload::decode);

    private static ServerSettingsRequestPayload decode(FriendlyByteBuf buf) {
        try {
            UUID sessionId = buf.readUUID();
            long seq = buf.readVarLong();
            if (sessionId == null || seq <= 0 || buf.isReadable()) {
                return new ServerSettingsRequestPayload(null, 0, false);
            }
            return new ServerSettingsRequestPayload(sessionId, seq);
        } catch (RuntimeException e) {
            // 截断或结构异常：不解析到任何可用请求
            return new ServerSettingsRequestPayload(null, 0, false);
        }
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
