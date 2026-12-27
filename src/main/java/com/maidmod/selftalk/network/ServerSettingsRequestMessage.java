package com.maidmod.selftalk.network;

import com.maidmod.selftalk.ServerSettingsService;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.PacketDistributor;

import java.util.UUID;
import java.util.function.Supplier;

/**
 * C2S：请求当前服务器及世界的完整设置快照。
 * <p>
 * 开头为非空 sessionId（UUID）与正 seq（VarLong），回包原样带回；
 * 不接收玩家身份、权限、女仆 UUID、配置路径、默认值或注册状态。
 */
public class ServerSettingsRequestMessage {

    private final UUID sessionId;
    private final long seq;
    private final boolean valid;

    public ServerSettingsRequestMessage(UUID sessionId, long seq) {
        this(sessionId, seq, sessionId != null && seq > 0);
    }

    private ServerSettingsRequestMessage(UUID sessionId, long seq, boolean valid) {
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

    public static void encode(ServerSettingsRequestMessage msg, FriendlyByteBuf buf) {
        buf.writeUUID(msg.sessionId);
        buf.writeVarLong(msg.seq);
    }

    public static ServerSettingsRequestMessage decode(FriendlyByteBuf buf) {
        try {
            UUID sessionId = buf.readUUID();
            long seq = buf.readVarLong();
            if (sessionId == null || seq <= 0 || buf.isReadable()) {
                return new ServerSettingsRequestMessage(null, 0, false);
            }
            return new ServerSettingsRequestMessage(sessionId, seq);
        } catch (RuntimeException e) {
            // 截断或结构异常：不解析到任何可用请求
            return new ServerSettingsRequestMessage(null, 0, false);
        }
    }

    public static void handle(ServerSettingsRequestMessage msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer serverPlayer = ctx.get().getSender();
            if (serverPlayer == null || !msg.isValid()
                    || !SelfTalkPackets.allowConfigPacket(serverPlayer.getUUID())) {
                return;
            }
            SelfTalkPackets.CHANNEL.send(PacketDistributor.PLAYER.with(() -> serverPlayer),
                    ServerSettingsResponseMessage.snapshot(serverPlayer, msg.sessionId, msg.seq,
                            ServerSettingsService.RESULT_OK_QUERY));
        });
        ctx.get().setPacketHandled(true);
    }
}
