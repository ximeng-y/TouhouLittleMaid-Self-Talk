package com.maidmod.selftalk;

import net.minecraft.nbt.NbtOps;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Neo 两组 Level 附件的生产共用 codec 往返，不创建服务器、Level 或女仆，
 * 不初始化外层附件注册表；只验证项目定义的数据格式与偏好读取语义。
 */
final class AutomaticDispatchSettingsFixture {
    private Map<String, Boolean> global = new HashMap<>();
    private Map<String, Map<String, Boolean>> maids = new HashMap<>();

    void global(UUID owner, boolean enabled) {
        if (enabled) global.remove(owner.toString());
        else global.put(owner.toString(), false);
    }

    void disabled(UUID owner, UUID maid, boolean disabled) {
        String ownerKey = owner.toString();
        Map<String, Boolean> inner = new HashMap<>(maids.getOrDefault(ownerKey, Map.of()));
        if (disabled) inner.put(maid.toString(), false);
        else inner.remove(maid.toString());
        if (inner.isEmpty()) maids.remove(ownerKey);
        else maids.put(ownerKey, inner);
    }

    void reload() {
        var globalCodec = SelfTalkAttachments.SettingsCodecs.GLOBAL_BOOL;
        var maidCodec = SelfTalkAttachments.SettingsCodecs.MAID_OVERRIDES;
        global = new HashMap<>(globalCodec.parse(NbtOps.INSTANCE,
                globalCodec.encodeStart(NbtOps.INSTANCE, global).getOrThrow()).getOrThrow());
        maids = new HashMap<>(maidCodec.parse(NbtOps.INSTANCE,
                maidCodec.encodeStart(NbtOps.INSTANCE, maids).getOrThrow()).getOrThrow());
    }

    boolean enabled(boolean customization, UUID owner, UUID maid) {
        return AutomaticDispatchRules.playerEnabled(() -> customization, () -> owner,
                uuid -> AutomaticDispatchRules.storedSelfTalkEnabled(global, uuid),
                uuid -> AutomaticDispatchRules.storedSelfTalkMaidDisabled(maids, uuid, maid));
    }

}
