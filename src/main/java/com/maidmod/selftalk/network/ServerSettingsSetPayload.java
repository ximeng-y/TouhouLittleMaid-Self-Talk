package com.maidmod.selftalk.network;

import com.maidmod.selftalk.MaidSelfTalkMod;
import com.maidmod.selftalk.ServerSetting;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * C2S：整页共用一次提交，只携带已修改字段的绝对目标值。
 * <p>
 * 开头为非空 sessionId（UUID）与正 seq（VarLong）；随后是 VarInt 项数（1～49），
 * 每项由无符号字节 ID 和按固定 ID 决定类型的值组成，按 ID 升序发送。
 * 拒绝越界项数、重复或未知 ID、非法布尔、截断或多余数据；结构非法时整包丢弃，
 * 绝不应用可解析的前半包。
 */
public final class ServerSettingsSetPayload implements CustomPacketPayload {

    private final UUID sessionId;
    private final long seq;
    private final Map<Integer, Object> targets;
    private final boolean valid;

    public ServerSettingsSetPayload(UUID sessionId, long seq, Map<Integer, Object> targets) {
        this.sessionId = sessionId;
        this.seq = seq;
        this.targets = targets == null ? Map.of() : new LinkedHashMap<>(targets);
        this.valid = sessionId != null && seq > 0
                && !this.targets.isEmpty() && this.targets.size() <= ServerSetting.COUNT;
    }

    private ServerSettingsSetPayload(UUID sessionId, long seq, Map<Integer, Object> targets, boolean valid) {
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

    public static final Type<ServerSettingsSetPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(MaidSelfTalkMod.MODID,
                    "server_settings_set"));

    public static final StreamCodec<FriendlyByteBuf, ServerSettingsSetPayload> STREAM_CODEC =
            StreamCodec.of(ServerSettingsSetPayload::encode, ServerSettingsSetPayload::decode);

    private static void encode(FriendlyByteBuf buf, ServerSettingsSetPayload payload) {
        buf.writeUUID(payload.sessionId);
        buf.writeVarLong(payload.seq);
        TreeMap<Integer, Object> sorted = new TreeMap<>(payload.targets);
        buf.writeVarInt(sorted.size());
        for (Map.Entry<Integer, Object> entry : sorted.entrySet()) {
            buf.writeByte(entry.getKey());
            ServerSetting.byId(entry.getKey()).encodeValue(buf, entry.getValue());
        }
    }

    private static ServerSettingsSetPayload decode(FriendlyByteBuf buf) {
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
            return new ServerSettingsSetPayload(sessionId, seq, targets, true);
        } catch (RuntimeException e) {
            // 截断、超长文本、非法布尔等结构错误：不应用任何前缀字段
            return invalid();
        }
    }

    private static ServerSettingsSetPayload invalid() {
        return new ServerSettingsSetPayload(null, 0, Map.of(), false);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
