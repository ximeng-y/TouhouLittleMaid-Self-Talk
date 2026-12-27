package com.maidmod.selftalk;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMMessage;

import java.util.List;

/**
 * 实际 {@code LLMCallback} 的请求内字段宿主。
 * <p>
 * 由 {@code InterChatToolLifecycleMixin} 直接挂到 TLM 回调实例。接口必须保持 public 且位于
 * mixin 包之外，否则目标类加载时无法实现包私有接口。
 */
public interface CallbackMessagesHost {

    /** 本次请求的来源，仅用于判断暂停期间是否追加末端状态提示 */
    enum PauseHintSource {
        NONE,
        PLAYER_CHAT,
        INTER_CHAT_RESPONDER
    }

    /** 本回调当前的暂停提示来源（默认 NONE） */
    PauseHintSource maid_self_talk$pauseHintSource();

    /** 设置本回调的暂停提示来源；null 视为 NONE */
    void maid_self_talk$setPauseHintSource(PauseHintSource source);

    /** 临时替换续发请求的消息列表；调用方负责在同步发送结束后恢复原列表 */
    void maid_self_talk$setMessages(List<LLMMessage> messages);

    /** 本回调首次请求实际注入的偷听消息及等价的无偷听版本；没有注入时为空上下文 */
    OverheardRequestContext maid_self_talk$overheardRequest();

    /** 绑定首次请求身份；同一回调的工具续发据此只替换确切的原消息对象 */
    void maid_self_talk$setOverheardRequest(OverheardRequestContext request);

    /** 仅在目标类已加载宿主接口时返回，不依赖正文或反射 */
    static CallbackMessagesHost of(LLMCallback callback) {
        return callback instanceof CallbackMessagesHost host ? host : null;
    }
}
