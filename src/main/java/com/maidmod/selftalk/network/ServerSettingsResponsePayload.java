package com.maidmod.selftalk.network;

import com.maidmod.selftalk.MaidSelfTalkMod;
import com.maidmod.selftalk.ServerSetting;
import com.maidmod.selftalk.ServerSettingsService;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/**
 * S2C：服务器设置的权威快照与保存结果。
 * <p>
 * 头后依次写结果码、canEdit、ID 3/39/40 对应的三个启动注册布尔、
 * 按 ID 0～48 固定顺序的全部值。失败同样重读权威值，不回显请求充当结果；
 * 结果文案走本地翻译，不传异常文本。
 */
public final class ServerSettingsResponsePayload implements CustomPacketPayload {

    private final UUID sessionId;
    private final long seq;
    private final int result;
    private final boolean canEdit;
    private final boolean registeredPauseTools;
    private final boolean registeredIdentityContext;
    private final boolean registeredIdentityTool;
    private final Object[] values;
    private final boolean valid;

    public ServerSettingsResponsePayload(UUID sessionId, long seq, int result, boolean canEdit,
                                         boolean registeredPauseTools, boolean registeredIdentityContext,
                                         boolean registeredIdentityTool, Object[] values) {
        this(sessionId, seq, result, canEdit, registeredPauseTools, registeredIdentityContext,
                registeredIdentityTool, values, sessionId != null && seq > 0
                        && result >= ServerSettingsService.RESULT_OK_QUERY
                        && result <= ServerSettingsService.RESULT_SAVE_FAILED
                        && values != null && values.length == ServerSetting.COUNT);
    }

    private ServerSettingsResponsePayload(UUID sessionId, long seq, int result, boolean canEdit,
                                          boolean registeredPauseTools, boolean registeredIdentityContext,
                                          boolean registeredIdentityTool, Object[] values, boolean valid) {
        this.sessionId = sessionId;
        this.seq = seq;
        this.result = result;
        this.canEdit = canEdit;
        this.registeredPauseTools = registeredPauseTools;
        this.registeredIdentityContext = registeredIdentityContext;
        this.registeredIdentityTool = registeredIdentityTool;
        this.values = values;
        this.valid = valid;
    }

    public UUID getSessionId() {
        return sessionId;
    }

    public long getSeq() {
        return seq;
    }

    public int getResult() {
        return result;
    }

    public boolean isCanEdit() {
        return canEdit;
    }

    public boolean isRegisteredPauseTools() {
        return registeredPauseTools;
    }

    public boolean isRegisteredIdentityContext() {
        return registeredIdentityContext;
    }

    public boolean isRegisteredIdentityTool() {
        return registeredIdentityTool;
    }

    public Object getValue(int id) {
        return values == null ? null : values[id];
    }

    public Object[] getValues() {
        return values;
    }

    public boolean isValid() {
        return valid;
    }

    public static final Type<ServerSettingsResponsePayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(MaidSelfTalkMod.MODID,
                    "server_settings_response"));

    public static final StreamCodec<FriendlyByteBuf, ServerSettingsResponsePayload> STREAM_CODEC =
            StreamCodec.of(ServerSettingsResponsePayload::encode, ServerSettingsResponsePayload::decode);

    /** 组装权威快照（服务端主线程调用）：读取处理当下的全部值与本次启动注册状态 */
    public static ServerSettingsResponsePayload snapshot(ServerPlayer player, UUID sessionId, long seq, int result) {
        ServerSettingsService.ReadState state = ServerSettingsService.read(player);
        return new ServerSettingsResponsePayload(sessionId, seq, result, state.canEdit(),
                state.pauseToolsRegistered(), state.identityContextRegistered(), state.identityToolRegistered(),
                state.values());
    }

    private static void encode(FriendlyByteBuf buf, ServerSettingsResponsePayload payload) {
        buf.writeUUID(payload.sessionId);
        buf.writeVarLong(payload.seq);
        buf.writeByte(payload.result);
        buf.writeBoolean(payload.canEdit);
        buf.writeBoolean(payload.registeredPauseTools);
        buf.writeBoolean(payload.registeredIdentityContext);
        buf.writeBoolean(payload.registeredIdentityTool);
        for (ServerSetting setting : ServerSetting.values()) {
            setting.encodeValue(buf, payload.values[setting.id()]);
        }
    }

    private static ServerSettingsResponsePayload decode(FriendlyByteBuf buf) {
        try {
            UUID sessionId = buf.readUUID();
            long seq = buf.readVarLong();
            int result = buf.readUnsignedByte();
            boolean canEdit = buf.readBoolean();
            boolean registeredPause = buf.readBoolean();
            boolean registeredIdentityContext = buf.readBoolean();
            boolean registeredIdentityTool = buf.readBoolean();
            Object[] values = new Object[ServerSetting.COUNT];
            for (ServerSetting setting : ServerSetting.values()) {
                values[setting.id()] = setting.decodeValue(buf);
            }
            if (buf.isReadable()) {
                return invalid();
            }
            return new ServerSettingsResponsePayload(sessionId, seq, result, canEdit, registeredPause,
                    registeredIdentityContext, registeredIdentityTool, values);
        } catch (RuntimeException e) {
            // 不完整或结构异常的快照：客户端丢弃整包
            return invalid();
        }
    }

    private static ServerSettingsResponsePayload invalid() {
        return new ServerSettingsResponsePayload(null, 0, 0, false,
                false, false, false, null, false);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
