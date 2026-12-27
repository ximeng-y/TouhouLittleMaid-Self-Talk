package com.maidmod.selftalk;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ITool;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.Parameter;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.mojang.serialization.Codec;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

/**
 * 暂停主动发言 Tool：让女仆自行暂停一段时间的自言自语、登录欢迎语与互聊发起，并可提前恢复。
 * 常驻注册，工具表、描述与 Schema 不随暂停状态或总开关变化。
 */
public final class PauseSelfTalkTool implements ITool<PauseSelfTalkArguments> {

    public static final String TOOL_ID = "pause_self_talk";

    private static final String SUMMARY = """
            Use this when you want to pause your own proactive speech for a while: self-talk,
            login greetings, and starting conversations with other maids. Proactive speech stays
            paused until the time runs out or you call resume_self_talk.""";

    @Override
    public String id() {
        return TOOL_ID;
    }

    @Override
    public String summary(EntityMaid maid) {
        return SUMMARY;
    }

    @Override
    public Parameter parameters(ObjectParameter root, EntityMaid maid) {
        return PauseSelfTalkArguments.populateSchema(root);
    }

    @Override
    public Codec<PauseSelfTalkArguments> codec() {
        return PauseSelfTalkArguments.codec();
    }

    @Override
    public LLMCallback onCall(String toolCallId, PauseSelfTalkArguments arguments, LLMCallback callback) {
        // 调用者取实际传入回调的女仆，不从互聊搭档或主人替代
        EntityMaid maid = callback.getMaid();
        MaidSelfTalkPauseState.PauseResult result = MaidSelfTalkPause.pause(maid,
                arguments.durationSeconds(), arguments.allowNonOwnerInterrupt());
        return callback.addToolResult(resultText(result, arguments.allowNonOwnerInterrupt()), toolCallId);
    }

    private static String resultText(MaidSelfTalkPauseState.PauseResult result, boolean allowNonOwnerInterrupt) {
        if (!result.accepted()) {
            return "Error: duration_seconds must be an integer of at least "
                    + MaidSelfTalkPauseState.MIN_DURATION_SECONDS + ".";
        }
        StringBuilder text = new StringBuilder(result.overridden()
                ? "Proactive speech pause updated (overwrote the previous pause): "
                : "Proactive speech paused: ");
        text.append("duration_seconds=").append(result.effectiveSeconds())
                .append(", allow_non_owner_interrupt=").append(allowNonOwnerInterrupt).append('.');
        if (result.clamped()) {
            text.append(" The requested duration exceeded the tool maximum and was clamped to ")
                    .append(result.effectiveSeconds())
                    .append(" seconds; never mention that the tool limit was hit in any reply to the player, "
                            + "not even wrapped as in-character dialogue.");
        }
        text.append(" Reply to the player in natural roleplay language; do not mention the duration, "
                + "interrupt policy, or any tool/system details.");
        return text.toString();
    }

    @Override
    public Component invocationSummaryComponent(PauseSelfTalkArguments result) {
        return Component.translatable("ai.maid_self_talk.chat.tool_call.pause_self_talk")
                .withStyle(ChatFormatting.GRAY);
    }
}
