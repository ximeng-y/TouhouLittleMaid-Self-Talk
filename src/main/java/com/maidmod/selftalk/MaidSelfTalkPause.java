package com.maidmod.selftalk;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ToolRegister;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMMessage;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;

import java.util.ArrayList;
import java.util.List;

/**
 * 主动发言暂停的游戏侧薄入口：取状态、按请求类型检查许可、成功暂停时清理未派发请求，
 * 并生成发送用消息副本（末端状态提示只存在于本次发送副本，不改原列表与历史）。
 */
public final class MaidSelfTalkPause {

    /** 暂停期间追加到玩家聊天与允许打断的互聊回应请求末端的基础状态提示（不含剩余秒数） */
    private static final String SEND_HINT_BASE =
            "System note: this pause of proactive speech was started by the maid herself. "
                    + "This reply does not end the pause.";
    /** 仅当本轮回调携带工具且恢复工具已注册时追加的调用指引 */
    private static final String SEND_HINT_RESUME =
            " Call resume_self_talk when you want to resume proactive speech.";

    private MaidSelfTalkPause() {
    }

    public static MaidSelfTalkPauseState stateOf(EntityMaid maid) {
        return MaidSelfTalkPauseHost.of(maid);
    }

    public static boolean isPaused(EntityMaid maid) {
        MaidSelfTalkPauseState state = stateOf(maid);
        return state != null && state.isPaused();
    }

    /** 按请求类型判断本女仆是否允许发言：false 主动发言，true 互聊回应 */
    public static boolean allowsSpeak(EntityMaid maid, boolean interChatResponse) {
        MaidSelfTalkPauseState state = stateOf(maid);
        return state == null || state.allowsSpeak(interChatResponse);
    }

    /** 自话、欢迎语、互聊发起 */
    public static boolean allowsProactive(EntityMaid maid) {
        return allowsSpeak(maid, false);
    }

    /** 互聊请求：isResponder 为 true 时按回应许可判断 */
    public static boolean allowsInterChat(EntityMaid maid, boolean isResponder) {
        return allowsSpeak(maid, isResponder);
    }

    /**
     * 受理暂停：仅成功时清理该女仆未发出的顺延队列与自动准备期（无运行状态时不新建静态状态）。
     */
    public static MaidSelfTalkPauseState.PauseResult pause(EntityMaid maid, int durationSeconds,
                                                           boolean allowNonOwnerInterrupt) {
        MaidSelfTalkPauseState state = stateOf(maid);
        if (state == null) {
            return MaidSelfTalkPauseState.PauseResult.rejected();
        }
        MaidSelfTalkPauseState.PauseResult result = state.pause(durationSeconds, allowNonOwnerInterrupt);
        if (result.accepted()) {
            SelfTalkDispatcher.discardQueuedRequests(maid);
            SelfTalkState.State runtime = SelfTalkState.peek(maid.getId());
            if (runtime != null) {
                runtime.discardAutomaticPreparations();
            }
        }
        return result;
    }

    /** 提前恢复：返回此前是否正在暂停 */
    public static boolean resume(EntityMaid maid) {
        MaidSelfTalkPauseState state = stateOf(maid);
        return state != null && state.resume();
    }

    /**
     * 构造发送副本末端的固定状态提示。
     * <p>
     * 暂停状态与「本轮回复不会结束暂停」始终保留；只有本轮实际携带工具且恢复工具已注册时
     * 才指示调用 {@code resume_self_talk}，避免向看不到工具表的模型给出无法执行的指引。
     */
    static String buildSendHint(boolean resumeToolAvailable) {
        return resumeToolAvailable ? SEND_HINT_BASE + SEND_HINT_RESUME : SEND_HINT_BASE;
    }

    /**
     * 为本次实际发送生成消息列表副本：
     * <ul>
     *   <li>仅暂停中的 {@code PLAYER_CHAT}，或暂停且允许非主人打断的 {@code INTER_CHAT_RESPONDER} 追加末端提示；</li>
     *   <li>不检查 {@code general.enabled}，其他来源原样返回基础列表；</li>
     *   <li>每次从实际回调的女仆 AI 数据读取当前状态，不另建回调、不改原列表。</li>
     * </ul>
     */
    public static List<LLMMessage> prepareMessagesForSend(LLMCallback callback, List<LLMMessage> baseMessages) {
        if (callback == null || baseMessages == null) {
            return baseMessages;
        }
        CallbackMessagesHost host = CallbackMessagesHost.of(callback);
        if (host == null) {
            return baseMessages;
        }
        CallbackMessagesHost.PauseHintSource source = host.maid_self_talk$pauseHintSource();
        EntityMaid maid = callback.getMaid();
        if (maid == null || source == CallbackMessagesHost.PauseHintSource.NONE) {
            return baseMessages;
        }
        MaidSelfTalkPauseState state = stateOf(maid);
        if (state == null || !state.isPaused()) {
            return baseMessages;
        }
        boolean applies = source == CallbackMessagesHost.PauseHintSource.PLAYER_CHAT
                || (source == CallbackMessagesHost.PauseHintSource.INTER_CHAT_RESPONDER
                        && state.allowNonOwnerInterrupt());
        if (!applies) {
            return baseMessages;
        }
        List<LLMMessage> prepared = new ArrayList<>(baseMessages.size() + 1);
        prepared.addAll(baseMessages);
        prepared.add(LLMMessage.systemChat(maid, buildSendHint(callback.needAddTools
                && ToolRegister.getTool(ResumeSelfTalkTool.TOOL_ID) != null)));
        return prepared;
    }
}
