package com.maidmod.selftalk.network;

import com.maidmod.selftalk.ServerSetting;
import com.maidmod.selftalk.ServerSettingsService;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.PacketDistributor;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * C2S：整页共用一次提交，只携带已修改字段的绝对目标值。
 * <p>
 * 开头为非空 sessionId（UUID）与正 seq（VarLong）；随后是 VarInt 项数（1～49），
 * 每项由无符号字节 ID 和按固定 ID 决定类型的值组成，按 ID 升序发送。
 * 拒绝越界项数、重复或未知 ID、非法布尔、截断或多余数据；结构非法时整包丢弃，
 * 绝不应用可解析的前半包。
 */
public class ServerSettingsSetMessage {

    private final UUID sessionId;
    private final long seq;
    private final Map<Integer, Object> targets;
    private final boolean valid;

    public ServerSettingsSetMessage(UUID sessionId, long seq, Map<Integer, Object> targets) {
        this.sessionId = sessionId;
        this.seq = seq;
        this.targets = targets == null ? Map.of() : new LinkedHashMap<>(targets);
        this.valid = sessionId != null && seq > 0
                && !this.targets.isEmpty() && this.targets.size() <= ServerSetting.COUNT;
    }

    private ServerSettingsSetMessage(UUID sessionId, long seq, Map<Integer, Object> targets, boolean valid) {
        this.sessionId = sessionId;
        this.seq = seq;
        this.targets = targets;
        this.valid = valid;
    }

    public UUID getSessionId() {
        return sessionId;
    }

    public long getSeq() {
        return seq;
    }

    public Map<Integer, Object> getTargets() {
        return targets;
    }

    public boolean isValid() {
        return valid;
    }

    public static void encode(ServerSettingsSetMessage msg, FriendlyByteBuf buf) {
        buf.writeUUID(msg.sessionId);
        buf.writeVarLong(msg.seq);
        TreeMap<Integer, Object> sorted = new TreeMap<>(msg.targets);
        buf.writeVarInt(sorted.size());
        for (Map.Entry<Integer, Object> entry : sorted.entrySet()) {
            buf.writeByte(entry.getKey());
            ServerSetting.byId(entry.getKey()).encodeValue(buf, entry.getValue());
        }
    }

    public static ServerSettingsSetMessage decode(FriendlyByteBuf buf) {
        try {
            UUID sessionId = buf.readUUID();
            long seq = buf.readVarLong();
            if (sessionId == null || seq <= 0) {
                return invalid();
            }
            int count = buf.readVarInt();
            if (count < 1 || count > ServerSetting.COUNT) {
                return invalid();
            }
            Map<Integer, Object> targets = new LinkedHashMap<>();
            int previousId = -1;
            for (int i = 0; i < count; i++) {
                int id = buf.readUnsignedByte();
                if (id <= previousId || id >= ServerSetting.COUNT) {
                    return invalid();
                }
                ServerSetting setting = ServerSetting.byId(id);
                if (setting == null) {
                    return invalid();
                }
                targets.put(id, setting.decodeValue(buf));
                previousId = id;
            }
            if (buf.isReadable()) {
                return invalid();
            }
            return new ServerSettingsSetMessage(sessionId, seq, targets, true);
        } catch (RuntimeException e) {
            // 截断、超长文本、非法布尔等结构错误：不应用任何前缀字段
            return invalid();
        }
    }

    private static ServerSettingsSetMessage invalid() {
        return new ServerSettingsSetMessage(null, 0, Map.of(), false);
    }

    public static void handle(ServerSettingsSetMessage msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer serverPlayer = ctx.get().getSender();
            if (serverPlayer == null || !msg.isValid()
                    || !SelfTalkPackets.allowConfigPacket(serverPlayer.getUUID())) {
                return;
            }
            int result = ServerSettingsService.save(serverPlayer, msg.targets);
            SelfTalkPackets.CHANNEL.send(PacketDistributor.PLAYER.with(() -> serverPlayer),
                    ServerSettingsResponseMessage.snapshot(serverPlayer, msg.sessionId, msg.seq, result));
        });
        ctx.get().setPacketHandled(true);
    }
}
