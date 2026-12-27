package com.maidmod.selftalk;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;

/**
 * 单只女仆的主动发言暂停状态：只保存剩余游戏 tick 与是否允许非主人打断。
 * <p>
 * 不引用女仆实体、TLM 回调或配置；时长归一化与边界集中在本类，NBT 读写只在存档／读档路径调用。
 */
public final class MaidSelfTalkPauseState {

    /** 省略时长时的默认暂停秒数 */
    public static final int DEFAULT_DURATION_SECONDS = 300;
    /** 合法下限（秒），小于该值拒绝且不改动旧状态 */
    public static final int MIN_DURATION_SECONDS = 60;
    /** 当前固定上限（秒），超过时夹紧后生效 */
    public static final int MAX_DURATION_SECONDS = 1200;

    private static final int TICKS_PER_SECOND = 20;
    private static final String TAG_KEY = "MaidSelfTalkPause";
    private static final String REMAINING_TICKS_KEY = "remainingPauseTicks";
    private static final String ALLOW_NON_OWNER_INTERRUPT_KEY = "allowNonOwnerInterrupt";

    /** 剩余暂停 tick；0 表示未暂停 */
    private int remainingPauseTicks;
    /** 是否允许非主人打断（互聊回应）；未暂停时恢复默认 true */
    private boolean allowNonOwnerInterrupt = true;

    public boolean isPaused() {
        return remainingPauseTicks > 0;
    }

    public int remainingPauseTicks() {
        return remainingPauseTicks;
    }

    public boolean allowNonOwnerInterrupt() {
        return allowNonOwnerInterrupt;
    }

    /**
     * 受理一次暂停或覆盖：低于下限直接拒绝且不改动旧字段；其余先夹紧秒数再转 tick。
     */
    public PauseResult pause(int requestedSeconds, boolean allowNonOwnerInterrupt) {
        if (requestedSeconds < MIN_DURATION_SECONDS) {
            return PauseResult.rejected();
        }
        boolean overridden = isPaused();
        int effectiveSeconds = Math.min(requestedSeconds, MAX_DURATION_SECONDS);
        boolean clamped = effectiveSeconds < requestedSeconds;
        this.remainingPauseTicks = effectiveSeconds * TICKS_PER_SECOND;
        this.allowNonOwnerInterrupt = allowNonOwnerInterrupt;
        return new PauseResult(true, overridden, clamped, effectiveSeconds);
    }

    /** 仅做纯内存递减；归零后即为未暂停状态，不创建对象、不写 NBT */
    public void tick() {
        if (remainingPauseTicks > 0) {
            remainingPauseTicks--;
        }
    }

    /** 提前恢复；返回此前是否正在暂停 */
    public boolean resume() {
        if (!isPaused()) {
            return false;
        }
        reset();
        return true;
    }

    /** 清空暂停状态并恢复默认打断策略 */
    public void reset() {
        remainingPauseTicks = 0;
        allowNonOwnerInterrupt = true;
    }

    /**
     * 纯业务许可入口：非回应（主动发言）要求未暂停；互聊回应允许在「允许非主人打断」时放行。
     * 主人聊天不经过本入口拦截。
     */
    public boolean allowsSpeak(boolean interChatResponse) {
        return !isPaused() || (interChatResponse && allowNonOwnerInterrupt);
    }

    /**
     * 写回父 tag：仅暂停时创建复合键；未暂停时移除可能残留的本功能键，其他父键原样保留。
     */
    public void writeToTag(CompoundTag parent) {
        if (!isPaused()) {
            parent.remove(TAG_KEY);
            return;
        }
        CompoundTag pause = new CompoundTag();
        pause.putInt(REMAINING_TICKS_KEY, remainingPauseTicks);
        pause.putBoolean(ALLOW_NON_OWNER_INTERRUPT_KEY, allowNonOwnerInterrupt);
        parent.put(TAG_KEY, pause);
    }

    /**
     * 从父 tag 读取：读取前先重置；缺少复合键或剩余 tick 非正时保持未暂停；
     * 缺少布尔字段时取默认 true。
     */
    public void readFromTag(CompoundTag parent) {
        reset();
        if (parent == null || !parent.contains(TAG_KEY, Tag.TAG_COMPOUND)) {
            return;
        }
        CompoundTag pause = parent.getCompound(TAG_KEY);
        int remaining = pause.getInt(REMAINING_TICKS_KEY);
        if (remaining <= 0) {
            return;
        }
        remainingPauseTicks = remaining;
        if (pause.contains(ALLOW_NON_OWNER_INTERRUPT_KEY)) {
            allowNonOwnerInterrupt = pause.getBoolean(ALLOW_NON_OWNER_INTERRUPT_KEY);
        }
    }

    /** 暂停操作的小结果值：供工具构造返回值与自检断言 */
    public record PauseResult(boolean accepted, boolean overridden, boolean clamped, int effectiveSeconds) {

        public static PauseResult rejected() {
            return new PauseResult(false, false, false, 0);
        }
    }
}
