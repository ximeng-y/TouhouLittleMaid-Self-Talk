package com.maidmod.selftalk;

import net.minecraft.nbt.CompoundTag;

import java.util.UUID;

/** Forge 的真实 SavedData 往返；Neo 移植时仅替换此存储适配器。 */
final class AutomaticDispatchSettingsFixture {
    private PlayerSettingsSavedData data = PlayerSettingsSavedData.load(new CompoundTag());

    void global(UUID owner, boolean enabled) {
        data.setSelfTalkEnabled(owner, enabled);
    }

    void disabled(UUID owner, UUID maid, boolean disabled) {
        data.setSelfTalkMaidDisabled(owner, maid, disabled);
    }

    void reload() {
        data = PlayerSettingsSavedData.load(data.save(new CompoundTag()));
    }

    boolean enabled(boolean customization, UUID owner, UUID maid) {
        return AutomaticDispatchRules.playerEnabled(() -> customization, () -> owner,
                uuid -> data.getSelfTalkEnabled(uuid), uuid -> data.isSelfTalkMaidDisabled(uuid, maid));
    }
}
