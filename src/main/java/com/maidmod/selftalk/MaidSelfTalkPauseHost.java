package com.maidmod.selftalk;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatData;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;

/**
 * 主动发言暂停状态的 AI 数据宿主。
 * <p>
 * 由 {@code MaidAIChatDataMixin} 为每个 {@code MaidAIChatData} 实例实现并挂载一份暂停对象；
 * 状态随女仆 AI 数据写入世界存档，不放静态运行表，跨卸载与重启由 NBT 继续。
 */
public interface MaidSelfTalkPauseHost {

    /** 本 AI 数据实例持有的暂停状态 */
    MaidSelfTalkPauseState maid_self_talk$pauseState();

    /** 按 AI 数据查找；宿主未挂载时返回 null（按未暂停处理） */
    static MaidSelfTalkPauseState of(MaidAIChatData data) {
        return data instanceof MaidSelfTalkPauseHost host ? host.maid_self_talk$pauseState() : null;
    }

    /** 按女仆查找；AI 数据为空时返回 null（按未暂停处理） */
    static MaidSelfTalkPauseState of(EntityMaid maid) {
        if (maid == null) {
            return null;
        }
        return of(maid.getAiChatManager());
    }
}
