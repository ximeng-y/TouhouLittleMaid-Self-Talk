package com.maidmod.selftalk;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 服务器设置权威读写与整页保存。
 * <p>
 * 只处理服务端主线程：读取处理当下的 45 个 COMMON 值与 4 个世界值；
 * 保存时先整体校验再写入，任一失败整批拒绝、零写入。
 * 不引用任何客户端类。
 */
public final class ServerSettingsService {

    /** 结果码：查询成功 */
    public static final int RESULT_OK_QUERY = 0;
    /** 结果码：保存成功 */
    public static final int RESULT_OK_SAVE = 1;
    /** 结果码：无权限 */
    public static final int RESULT_NO_PERMISSION = 2;
    /** 结果码：校验失败 */
    public static final int RESULT_VALIDATION_FAILED = 3;
    /** 结果码：保存失败（写入或落盘异常） */
    public static final int RESULT_SAVE_FAILED = 4;

    private ServerSettingsService() {
    }

    /**
     * 一次权威读取的结果。
     *
     * @param canEdit                   当前请求者是否可修改（每次按 OP ≥ 2 或单人房主重新判定）
     * @param pauseToolsRegistered      本次启动是否实际注册了暂停与恢复工具（ID 3）
     * @param identityContextRegistered 本次启动是否实际注册了附近女仆身份上下文（ID 39）
     * @param identityToolRegistered    本次启动是否实际注册了附近女仆查询工具（ID 40）
     * @param values                    按 ID 0～48 的当前权威值（存储侧口径）
     */
    public record ReadState(boolean canEdit, boolean pauseToolsRegistered,
                            boolean identityContextRegistered, boolean identityToolRegistered,
                            Object[] values) {
        public Object value(int id) {
            return values[id];
        }
    }

    /** 读取当前权威值与本次启动注册状态；普通玩家同样可查全部 49 项 */
    public static ReadState read(ServerPlayer player) {
        Object[] values = new Object[ServerSetting.COUNT];
        for (ServerSetting setting : ServerSetting.values()) {
            values[setting.id()] = setting.read(player.server);
        }
        return new ReadState(
                PlayerSettingsStore.isPrebuiltReuseAdmin(player),
                SelfTalkMaidExtension.isPauseToolsRegistered(),
                SelfTalkMaidExtension.isNearbyMaidContextRegistered(),
                SelfTalkMaidExtension.isNearbyMaidToolRegistered(),
                values);
    }

    /**
     * 整页保存：只写入本次有变化的字段。
     * <p>
     * 顺序：权限判定 → 全量校验 → 写变化的 COMMON 并显式保存一次（失败则还原并停止）→
     * 写变化的世界设置（ID 47 放最后）。两类存储不是一次磁盘事务，失败后由调用方重读实际状态。
     *
     * @param targets 目标字段 ID → 存储侧值（已按固定 ID 解码）
     * @return {@link #RESULT_OK_SAVE} 等结果码
     */
    public static int save(ServerPlayer player, Map<Integer, Object> targets) {
        if (player == null) {
            return RESULT_NO_PERMISSION;
        }
        // 权限每次重新判定，不信任客户端快照或界面状态
        if (!PlayerSettingsStore.isPrebuiltReuseAdmin(player)) {
            return RESULT_NO_PERMISSION;
        }
        if (targets == null || targets.isEmpty()) {
            return RESULT_VALIDATION_FAILED;
        }
        MinecraftServer server = player.server;
        Object[] current = new Object[ServerSetting.COUNT];
        for (ServerSetting setting : ServerSetting.values()) {
            current[setting.id()] = setting.read(server);
        }
        Object[] candidate = current.clone();
        for (Map.Entry<Integer, Object> entry : targets.entrySet()) {
            Integer id = entry.getKey();
            ServerSetting setting = id == null ? null : ServerSetting.byId(id);
            if (setting == null || !setting.isValidValue(entry.getValue())) {
                return RESULT_VALIDATION_FAILED;
            }
            candidate[id] = entry.getValue();
        }
        // 整体校验：类型、有限性、存储范围与四对上下限
        for (ServerSetting setting : ServerSetting.values()) {
            if (!setting.isValidValue(candidate[setting.id()])) {
                return RESULT_VALIDATION_FAILED;
            }
        }
        for (int[] pair : ServerSetting.INTERVAL_PAIRS) {
            int min = (Integer) candidate[pair[0]];
            int max = (Integer) candidate[pair[1]];
            if (max < min) {
                return RESULT_VALIDATION_FAILED;
            }
        }

        List<ServerSetting> changedCommon = new ArrayList<>();
        List<ServerSetting> changedWorld = new ArrayList<>();
        for (ServerSetting setting : ServerSetting.values()) {
            if (Objects.equals(candidate[setting.id()], current[setting.id()])) {
                continue;
            }
            if (setting.isCommon()) {
                changedCommon.add(setting);
            } else {
                changedWorld.add(setting);
            }
        }

        if (!changedCommon.isEmpty()) {
            try {
                for (ServerSetting setting : changedCommon) {
                    setting.write(server, candidate[setting.id()]);
                }
                Config.SPEC.save();
            } catch (Exception e) {
                MaidSelfTalkMod.LOGGER.error("Failed to save COMMON server settings, restoring previous values", e);
                // 还原本次改过的原值并尝试保存还原；停止世界写入
                for (ServerSetting setting : changedCommon) {
                    try {
                        setting.write(server, current[setting.id()]);
                    } catch (Exception restoreError) {
                        MaidSelfTalkMod.LOGGER.error("Failed to restore COMMON setting {}", setting.key(), restoreError);
                    }
                }
                try {
                    Config.SPEC.save();
                } catch (Exception restoreSaveError) {
                    MaidSelfTalkMod.LOGGER.error("Failed to save restored COMMON settings", restoreSaveError);
                }
                return RESULT_SAVE_FAILED;
            }
        }

        if (!changedWorld.isEmpty()) {
            try {
                // ID 47 放最后：关闭个人参数权限时清空取消跟随表
                for (ServerSetting setting : changedWorld) {
                    if (setting != ServerSetting.ALLOW_PERSONAL) {
                        setting.write(server, candidate[setting.id()]);
                    }
                }
                if (changedWorld.contains(ServerSetting.ALLOW_PERSONAL)) {
                    ServerSetting.ALLOW_PERSONAL.write(server, candidate[ServerSetting.ALLOW_PERSONAL.id()]);
                }
            } catch (Exception e) {
                MaidSelfTalkMod.LOGGER.error("Failed to write world server settings", e);
                return RESULT_SAVE_FAILED;
            }
        }
        return RESULT_OK_SAVE;
    }
}
