package com.maidmod.selftalk;

import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMMessage;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 一次真实请求里实际注入的偷听 USER 消息及其等价无偷听版本。
 * <p>
 * 两者在构造请求时同时生成，续发只按消息对象身份替换原消息，不扫描 ASSISTANT、TOOL 或正文中的标签。
 * 原列表不被修改，工具历史和其他消息元数据保持原样。
 */
public record OverheardRequestContext(LLMMessage originalMessage, LLMMessage cleanMessage) {

    private static final OverheardRequestContext EMPTY = new OverheardRequestContext(null, null);

    public OverheardRequestContext {
        if ((originalMessage == null) != (cleanMessage == null)) {
            throw new IllegalArgumentException("originalMessage and cleanMessage must both be null or non-null");
        }
    }

    public static OverheardRequestContext empty() {
        return EMPTY;
    }

    /**
     * 用同一消息的纯文本版本建立上下文；空偷听块不会建立替换关系。
     */
    public static OverheardRequestContext withCleanText(LLMMessage original, String cleanText) {
        Objects.requireNonNull(original, "original");
        if (cleanText == null || Objects.equals(cleanText, original.message())) {
            return EMPTY;
        }
        return new OverheardRequestContext(original,
                new LLMMessage(original.role(), cleanText, original.gameTime(),
                        original.toolCalls(), original.toolCallId()));
    }

    public boolean hasReplacement() {
        return originalMessage != null;
    }

    /**
     * 返回仅替换确切原消息对象的请求副本；找不到该对象时原样返回输入列表。
     */
    public List<LLMMessage> replaceIn(List<LLMMessage> messages) {
        if (!hasReplacement() || messages == null) {
            return messages;
        }
        for (int i = 0; i < messages.size(); i++) {
            if (messages.get(i) == originalMessage) {
                List<LLMMessage> result = new ArrayList<>(messages);
                result.set(i, cleanMessage);
                return result;
            }
        }
        return messages;
    }
}
