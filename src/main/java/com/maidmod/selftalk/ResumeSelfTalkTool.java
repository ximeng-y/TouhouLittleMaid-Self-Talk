package com.maidmod.selftalk;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ITool;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.Parameter;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.mojang.serialization.Codec;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Unit;

/**
 * 结束主动发言暂停 Tool：无参，提前结束当前暂停；未暂停时返回错误。
 * 常驻注册，工具表、描述与 Schema 不随暂停状态变化。
 */
public final class ResumeSelfTalkTool implements ITool<Unit> {

    public static final String TOOL_ID = "resume_self_talk";

    private static final String SUMMARY = """
            Use this when you want to resume your proactive speech now instead of waiting for
            the pause to end.""";

    private static final Codec<Unit> CODEC = Codec.unit(Unit.INSTANCE);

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
        // 无参工具：不向 root 添加任何属性
        return root;
    }

    @Override
    public Codec<Unit> codec() {
        return CODEC;
    }

    @Override
    public LLMCallback onCall(String toolCallId, Unit result, LLMCallback callback) {
        boolean resumed = MaidSelfTalkPause.resume(callback.getMaid());
        String body = resumed
                ? "Proactive speech resumed. Reply in natural roleplay language without mentioning "
                        + "tools or system details."
                : "Error: proactive speech is not currently paused. Reply in natural roleplay language; "
                        + "do not expose tool errors or system wording to the player.";
        return callback.addToolResult(body, toolCallId);
    }

    @Override
    public Component invocationSummaryComponent(Unit result) {
        return Component.translatable("ai.maid_self_talk.chat.tool_call.resume_self_talk")
                .withStyle(ChatFormatting.GRAY);
    }
}
