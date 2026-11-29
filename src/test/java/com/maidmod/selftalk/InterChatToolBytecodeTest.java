package com.maidmod.selftalk;

import java.util.List;
import java.util.Map;

/** 只锁定工具绑定相关的真实方法跳转、接收者与参数来源，不加载实体、不绑定整个方法的字节摘要。 */
final class InterChatToolBytecodeTest {
    private static final String MOD = "com/maidmod/selftalk/";
    private static final String TLM = "com/github/tartaricacid/touhoulittlemaid/";
    private static final String CALLBACK = TLM + "ai/manager/entity/LLMCallback";
    private static final String MANAGER = TLM + "ai/manager/entity/MaidAIChatManager";
    private static final String MESSAGE = TLM + "ai/service/llm/LLMMessage";
    private static final String CLIENT = TLM + "ai/service/llm/LLMClient";
    private static final String BINDING = MOD + "InterChatFlow$FormalBinding";
    private static int checks;

    static void run() throws Exception {
        Map<String, List<String>> service = methods(MOD + "MaidInterChatService");
        List<String> dispatch = method(service, "dispatchInterChat");
        sequence("正式派发绑定本轮 maid、manager、request、prepared.messages", dispatch,
                "2a", "2b", "19 13", "2d",
                "b6 " + MOD + "HistoryContextSession$PreparedRequest.messages()");
        check("正式派发必须且仅使用一次共同绑定入口",
                count(dispatch, "b8 " + MOD + "InterChatFlow.dispatchFormal(") == 1);
        check("正式派发不能绕过绑定直接构造回调",
                count(dispatch, "bb " + MOD + "InterChatCallback") == 0);
        check("client 必须在 send lambda 中延迟获取",
                count(dispatch, "b9 " + TLM + "ai/service/llm/LLMSite.client()") == 0);
        List<String> sender = uniqueContaining(service, "b9 " + CLIENT + ".chat(");
        sequence("发送的是 send lambda 收到的回调", sender, "2a",
                "b9 " + TLM + "ai/service/llm/LLMSite.client()", "2b", "b9 " + CLIENT + ".chat(");
        List<String> factory = uniqueContaining(service, "bb " + MOD + "InterChatCallback");
        lambdaTarget("正式派发确实绑定工厂 lambda", dispatch, service, factory, MOD + "MaidInterChatService");
        lambdaTarget("正式派发确实绑定延迟发送 lambda", dispatch, service, sender, MOD + "MaidInterChatService");
        check("登记口确实是本请求 attachFormalCallback",
                count(dispatch, "ba " + MOD + "InterChatRequest.attachFormalCallback(") == 1);
        check("正式工厂只创建一个绑定回调", count(factory, "bb " + MOD + "InterChatCallback") == 1);
        sequence("工厂传入收到的绑定，不重建或换绑", factory,
                "bb " + MOD + "InterChatCallback", "59", "19 9");
        check("工厂使用包含 FormalBinding 的唯一构造器",
                count(factory, "b7 " + MOD + "InterChatCallback.<init>(L" + BINDING + ";") == 1);
        check("令牌取绑定 speaker，而非重新选择搭档",
                count(factory, "b6 " + BINDING + ".speaker()") == 1);

        Map<String, List<String>> callback = methods(MOD + "InterChatCallback");
        List<String> constructor = method(callback, "<init>");
        sequence("父构造器使用绑定 manager 和实际消息列表", constructor,
                "2a", "2b", "b6 " + BINDING + ".manager()", "c0 " + MANAGER,
                "2b", "b6 " + BINDING + ".messages()",
                "b7 " + CALLBACK + ".<init>(L" + MANAGER + ";Ljava/util/List;)V");
        sequence("回调请求身份来自同一绑定", constructor, "2a", "2b",
                "b6 " + BINDING + ".request()", "c0 " + MOD + "InterChatRequest",
                "b5 " + MOD + "InterChatCallback.request");
        check("addToolResult 必须经过作废和心跳入口",
                count(method(callback, "addToolResult"), "b8 " + MOD + "InterChatFlow.toolResult(") == 1);
        List<String> append = uniqueContaining(callback, "b7 " + CALLBACK + ".addToolResult(");
        List<String> addTool = method(callback, "addToolResult");
        lambdaTarget("结果入口确实调用父类写回 lambda", addTool, callback, append, MOD + "InterChatCallback");
        check("结果入口绑定实际作废判定和心跳",
                count(addTool, "ba " + MOD + "InterChatCallback.isCancelled()") == 1
                        && count(addTool, "ba " + MOD + "InterChatCallback.refreshPendingHeartbeat()") == 1);
        sequence("实际写回调用父类，接收者和 result/toolId 不换绑", append,
                "2a", "2b", "2c", "b7 " + CALLBACK + ".addToolResult(", "b0");
        List<String> batch = uniqueContaining(callback, "b7 " + CALLBACK + ".onFunctionCall(");
        List<String> functionCall = method(callback, "onFunctionCall");
        lambdaTarget("工具批次确实调用父类批次 lambda", functionCall, callback, batch, MOD + "InterChatCallback");
        check("工具批次绑定实际许可判定",
                count(functionCall, "ba " + MOD + "InterChatCallback.isCancelled()") == 1);
        List<String> chainPermission = method(callback, "lambda$onFunctionCall$0");
        lambdaTarget("工具批次确实核对本链续接许可", functionCall, callback,
                chainPermission, MOD + "InterChatCallback");
        check("本链续接判定未被空适配口替换",
                count(chainPermission, "b6 " + MOD + "InterChatChain.canChain()") == 1);
        sequence("工具批次进入真实 TLM 父类", batch,
                "2a", "2b", "2c", "b7 " + CALLBACK + ".onFunctionCall(");

        Map<String, List<String>> tlm = methods(CALLBACK);
        List<String> nativeConstructor = tlm.get("<init>(L" + MANAGER + ";Ljava/util/List;Z)V");
        check("TLM 三参构造器存在", nativeConstructor != null);
        sequence("TLM 从绑定 manager 捕获 maid", nativeConstructor,
                "2a", "2b", "b6 " + MANAGER + ".getMaid()", "b5 " + CALLBACK + ".maid");
        sequence("TLM 保存构造时绑定的 manager 和原消息列表", nativeConstructor,
                "2a", "2b", "b5 " + CALLBACK + ".chatManager",
                "2a", "2c", "b5 " + CALLBACK + ".messages");
        List<String> tool = method(tlm, "addToolResult");
        sequence("TLM 写回接收者的消息列表，保留 toolCallId", tool,
                "2a", "b4 " + CALLBACK + ".messages", "2a", "b4 " + CALLBACK + ".maid",
                "2b", "2c", "b8 " + MESSAGE + ".toolChat(", "b9 java/util/List.add(");
        sequence("TLM addToolResult 返回原回调", tool,
                "b6 " + MANAGER + ".addToolHistory(", "2a", "b0");
        List<String> onFunction = method(tlm, "onFunctionCall");
        check("TLM assistant(tool_calls) 仍写本请求列表",
                count(onFunction, "b8 " + MESSAGE + ".assistantChat(") == 1
                        && count(onFunction, "b9 java/util/List.add(") == 1);
        List<String> error = method(tlm, "onToolErrorCall");
        sequence("TLM 失败结果写回捕获的 nextCallback 和 toolCallId", error,
                "2d", "2c", "2b", "b6 " + TLM + "ai/service/llm/openai/response/ToolCall.getId()",
                "b6 " + CALLBACK + ".addToolResult(", "b0");
        List<String> continuation = method(tlm, "lambda$onFunctionCall$2");
        List<String> singleTool = method(tlm, "executeSingleToolCall");
        sequence("TLM 单工具捕获原批次 nextCallback", singleTool, "2c",
                "b6 " + CALLBACK + "$ToolBatchResult.nextCallback()", "3a 5");
        List<String> merge = method(tlm, "lambda$executeSingleToolCall$5");
        lambdaTarget("TLM 异步单工具确实进入被 Mixin 守卫的合并", singleTool, tlm, merge, CALLBACK);
        sequence("TLM 工具失败写原 nextCallback 并保留原批次", merge, "2a", "2b", "19 7", "2c",
                "b6 " + CALLBACK + ".onToolErrorCall(", "57", "2d", "b0");
        lambdaTarget("TLM 工具批次确实进入被 Mixin 守卫的续发",
                method(tlm, "lambda$onFunctionCall$3"), tlm, continuation, CALLBACK);
        sequence("TLM 客户端续发批次返回的 nextCallback", continuation,
                "2b", "2c", "b6 " + CALLBACK + "$ToolBatchResult.nextCallback()", "b9 " + CLIENT + ".chat(");
        check("TLM 多工具/子 agent 出口仍保留",
                count(continuation, "b6 " + CALLBACK + "$ToolBatchResult.sideCallbacks()") == 1);

        Map<String, List<String>> mixin = methods(MOD + "mixin/InterChatToolLifecycleMixin");
        for (String guard : List.of("maid_self_talk$blockSingleToolCall", "maid_self_talk$blockToolBatchMerge",
                "maid_self_talk$blockToolChainDispatch")) {
            check(guard + " 查作废状态",
                    count(method(mixin, guard), "b6 " + MOD
                            + "mixin/InterChatToolLifecycleMixin.maid_self_talk$isStopped()") == 1);
        }
        sequence("作废中间合并返回捕获的原批次，不替换下一轮",
                method(mixin, "maid_self_talk$blockToolBatchMerge"), "19 7", "2d",
                "b6 org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable.setReturnValue(");
        check("作废最终派发仍取消",
                count(method(mixin, "maid_self_talk$blockToolChainDispatch"),
                        "b6 org/spongepowered/asm/mixin/injection/callback/CallbackInfo.cancel()") == 1);
        for (String history : List.of("maid_self_talk$skipToolCallHistory", "maid_self_talk$skipToolResultHistory",
                "maid_self_talk$skipSubAgentToolHistory")) {
            List<String> body = method(mixin, history);
            check(history + " 只隔离自主历史且保留普通玩家 original",
                    count(body, "b6 " + MOD + "mixin/InterChatToolLifecycleMixin.maid_self_talk$isAutonomousHost()") == 1
                            && count(body, "b9 com/llamalad7/mixinextras/injector/wrapoperation/Operation.call(") == 1
                            && count(body, "b9 java/util/List.add(") == 0);
        }
        System.out.println("InterChatToolBytecodeTest: all " + checks + " checks passed");
    }

    private static Map<String, List<String>> methods(String owner) throws Exception {
        return TlmMixinTargetTest.methodInstructions(owner + ".class");
    }

    private static List<String> method(Map<String, List<String>> methods, String name) {
        List<List<String>> found = methods.entrySet().stream()
                .filter(entry -> entry.getKey().startsWith(name + "(")).map(Map.Entry::getValue).toList();
        check("唯一方法 " + name, found.size() == 1);
        return found.get(0);
    }

    private static List<String> uniqueContaining(Map<String, List<String>> methods, String instruction) {
        List<List<String>> found = methods.values().stream().filter(body -> count(body, instruction) > 0).toList();
        check("唯一调用宿主 " + instruction, found.size() == 1);
        return found.get(0);
    }

    private static long count(List<String> body, String prefix) {
        return body.stream().filter(instruction -> matches(instruction, prefix)).count();
    }

    private static void lambdaTarget(String name, List<String> caller, Map<String, List<String>> methods,
                                     List<String> target, String owner) {
        String method = methods.entrySet().stream().filter(entry -> entry.getValue() == target)
                .map(Map.Entry::getKey).findFirst().orElseThrow();
        check(name, count(caller, "ba " + owner + "." + method) == 1);
    }

    private static boolean matches(String instruction, String expected) {
        // 局部变量和无操作数指令必须精确匹配；引用前缀包含完整成员名与 '('，不做常量池子串判断。
        return expected.contains(".") ? instruction.startsWith(expected) : instruction.equals(expected);
    }

    private static void sequence(String name, List<String> body, String... expected) {
        for (int i = 0; i <= body.size() - expected.length; i++) {
            boolean same = true;
            for (int j = 0; j < expected.length; j++) {
                same &= matches(body.get(i + j), expected[j]);
            }
            if (same) {
                check(name, true);
                return;
            }
        }
        throw new AssertionError(name + "：缺少实际指令序列 " + List.of(expected));
    }

    private static void check(String name, boolean condition) {
        checks++;
        if (!condition) {
            throw new AssertionError(name);
        }
    }
}
