package com.maidmod.selftalk;

import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMMessage;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.Role;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.response.ToolCall;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * 独立 JVM 不实例化 Minecraft 实体。行为侧捕获生产正式入口实际交给构造器、登记口和客户端的绑定，
 * 使用 TLM 消息 DTO；方法内字节码侧核对真实构造器、父类写回、工具错误写回和续发路径。
 * 记录适配口不选择 A/B/新轮列表，也不接受调用者提供的返回回调。工具执行与服务端线程调度不在覆盖范围。
 */
final class InterChatToolBindingTest {
    private static int checks;

    static void behavior() {
        Fixture f = new Fixture();
        ToolCallback a = f.dispatch("A", f.aManager, f.aRequest, f.aPrepared);
        ToolCallback b = f.dispatch("B", f.bManager, f.bRequest, f.bPrepared);
        ToolCallback nextA = f.dispatch("A", f.aManager, f.nextARequest, f.nextAPrepared);
        check("生产入口绑定 A/B/A 新轮的 speaker、manager、request",
                a.binding.speaker().equals("A") && a.binding.manager() == f.aManager
                        && a.binding.request() == f.aRequest
                        && b.binding.speaker().equals("B") && b.binding.manager() == f.bManager
                        && b.binding.request() == f.bRequest
                        && nextA.binding.manager() == f.aManager && nextA.binding.request() == f.nextARequest);
        check("生产入口先构造登记，再访问客户端发送", f.order.equals(List.of(
                "construct:A1", "attach:A1", "client:A1", "send:A1",
                "construct:B2", "attach:B2", "client:B2", "send:B2",
                "construct:A3", "attach:A3", "client:A3", "send:A3")));
        check("首次客户端收到已登记的真实构造结果", f.sent.equals(List.of(a, b, nextA)));
        check("A/B/新轮/玩家和准备快照无列表别名",
                a.binding.messages() != b.binding.messages() && a.binding.messages() != nextA.binding.messages()
                        && a.binding.messages() != f.aPrepared && b.binding.messages() != f.bPrepared
                        && nextA.binding.messages() != f.nextAPrepared && a.binding.messages() != f.player);

        a.tool("A-ok", CompletableFuture.completedFuture("ok"));
        checkResult("A 成功", f, a, "A-ok", "ok", 2);
        check("A 旧轮工具不刷新新轮心跳", f.heartbeats == 0);
        b.tool("B-error", CompletableFuture.failedFuture(new IllegalStateException("failed")));
        checkResult("B 工具失败", f, b, "B-error", "Exception failed, JSON is: {}", 2);
        b.tool("B-empty", CompletableFuture.completedFuture(""));
        checkResult("B 空工具结果", f, b, "B-empty", "", 4);
        nextA.tool("A-next", CompletableFuture.completedFuture("next"));
        checkResult("A 新轮成功", f, nextA, "A-next", "next", 2);
        check("只刷新当前 B 与 A 新轮", f.heartbeats == 3);
        check("工具结果没有污染另外三份请求", a.binding.messages().size() == 3
                && b.binding.messages().size() == 5 && nextA.binding.messages().size() == 3
                && f.player.equals(List.of(message("player")))
                && f.aPrepared.equals(List.of(message("A-context")))
                && f.bPrepared.equals(List.of(message("B-context")))
                && f.nextAPrepared.equals(List.of(message("A-next-context"))));
        check("客户端续发顺序保留每个绑定回调", f.sent.equals(List.of(a, b, nextA, a, b, b, nextA)));

        // 工具已经在途时作废：失败和成功的迟到结果都不能写回或续发。
        for (boolean failure : List.of(false, true)) {
            Fixture late = new Fixture();
            ToolCallback old = late.dispatch("A", late.aManager, late.aRequest, late.aPrepared);
            CompletableFuture<String> result = new CompletableFuture<>();
            old.tool("late", result);
            List<LLMMessage> before = List.copyOf(old.binding.messages());
            ToolCallback fresh = late.dispatch("A", late.aManager, late.nextARequest, late.nextAPrepared);
            late.aRequest.token.invalidate();
            if (failure) {
                result.completeExceptionally(new IllegalStateException("late failure"));
            } else {
                result.complete("late success");
            }
            check("作废迟到 " + failure + " 不写结果、不刷新、不续发",
                    old.binding.messages().equals(before) && late.heartbeats == 0
                            && late.sent.equals(List.of(old, fresh))
                            && fresh.binding.messages().equals(late.nextAPrepared));
            old.tool("after-cancel", CompletableFuture.completedFuture("ignored"));
            check("作废后新工具批次不写 assistant/tool", old.binding.messages().equals(before));
        }
        Fixture synchronous = new Fixture();
        try {
            InterChatFlow.dispatchFormal("A", synchronous.aManager, synchronous.aRequest, synchronous.aPrepared,
                    binding -> {
                        synchronous.order.add("construct");
                        return new ToolCallback(synchronous, binding);
                    }, (request, callback) -> {
                        synchronous.order.add("attach");
                        synchronous.attached.put(request, callback);
                    }, callback -> {
                        check("访问客户端抛错前回调已登记",
                                synchronous.attached.get(callback.binding.request()) == callback);
                        synchronous.order.add("client");
                        throw new IllegalStateException("client unavailable");
                    });
            throw new AssertionError("发送异常必须传播给生产收尾口");
        } catch (IllegalStateException expected) {
            check("同步客户端异常保留构造登记访问顺序",
                    synchronous.order.equals(List.of("construct", "attach", "client")));
        }
        System.out.println("InterChatToolBindingTest behavior: " + checks + " checks passed");
    }

    private static void checkResult(String name, Fixture f, ToolCallback callback,
                                    String id, String text, int index) {
        List<LLMMessage> messages = callback.binding.messages();
        LLMMessage assistant = messages.get(index - 1);
        LLMMessage tool = messages.get(index);
        check(name + " 保留 assistant/tool 配对和 toolCallId",
                assistant.role() == Role.ASSISTANT && assistant.toolCalls().get(0).getId().equals(id)
                        && tool.role() == Role.TOOL && id.equals(tool.toolCallId()) && text.equals(tool.message()));
        ToolCallback sent = f.sent.get(f.sent.size() - 1);
        check(name + " 客户端收到原回调、manager、request 和实际写回列表",
                sent == callback && sent.binding.manager() == callback.binding.manager()
                        && sent.binding.request() == callback.binding.request()
                        && sent.binding.messages() == messages
                        && f.attached.get(sent.binding.request()) == sent);
    }

    private static LLMMessage message(String text) {
        return new LLMMessage(Role.USER, text, 0);
    }

    private static final class Request {
        final String name;
        final SelfTalkRequestToken token = SelfTalkRequestToken.withGeneration(10, new SelfTalkRequestToken.Generation());
        Request(String name) { this.name = name; }
    }

    private static final class Fixture {
        final Object aManager = new Object();
        final Object bManager = new Object();
        final Request aRequest = new Request("A1");
        final Request bRequest = new Request("B2");
        final Request nextARequest = new Request("A3");
        final List<LLMMessage> player = new ArrayList<>(List.of(message("player")));
        final List<LLMMessage> aPrepared = new ArrayList<>(List.of(message("A-context")));
        final List<LLMMessage> bPrepared = new ArrayList<>(List.of(message("B-context")));
        final List<LLMMessage> nextAPrepared = new ArrayList<>(List.of(message("A-next-context")));
        final Map<Request, ToolCallback> attached = new HashMap<>();
        final Map<Object, Request> pending = new HashMap<>();
        final List<ToolCallback> sent = new ArrayList<>();
        final List<String> order = new ArrayList<>();
        int heartbeats;

        ToolCallback dispatch(String speaker, Object manager, Request request, List<LLMMessage> prepared) {
            pending.put(manager, request);
            InterChatFlow.dispatchFormal(speaker, manager, request, prepared, binding -> {
                order.add("construct:" + binding.request().name);
                return new ToolCallback(this, binding);
            }, (boundRequest, callback) -> {
                order.add("attach:" + boundRequest.name);
                attached.put(boundRequest, callback);
            }, callback -> {
                order.add("client:" + callback.binding.request().name);
                send(callback);
            });
            return sent.get(sent.size() - 1);
        }

        void send(ToolCallback callback) {
            check("客户端只收到发送前登记的回调", attached.get(callback.binding.request()) == callback);
            order.add("send:" + callback.binding.request().name);
            sent.add(callback);
        }
    }

    /** 只记录 TLM 消息追加和客户端出口；真实 TLM 的追加/返回/派发指令由下方逐方法核对。 */
    private static final class ToolCallback {
        final Fixture fixture;
        final InterChatFlow.FormalBinding<String, Object, Request, LLMMessage> binding;

        ToolCallback(Fixture fixture, InterChatFlow.FormalBinding<String, Object, Request, LLMMessage> binding) {
            this.fixture = fixture;
            this.binding = binding;
        }

        boolean cancelled() { return !binding.request().token.isValid(); }

        void tool(String id, CompletableFuture<String> result) {
            InterChatFlow.toolBatch(this::cancelled, () -> true, () -> {
                ToolCall call = new ToolCall(id, null);
                binding.messages().add(new LLMMessage(Role.ASSISTANT, "", 0, List.of(call), null));
                result.whenComplete((text, failure) -> {
                    String value = failure == null ? text : "Exception " + failure.getLocalizedMessage() + ", JSON is: {}";
                    ToolCallback next = InterChatFlow.toolResult(this::cancelled, () -> {
                        binding.messages().add(new LLMMessage(Role.TOOL, value, 0, null, call.getId()));
                        return this;
                    }, () -> {
                        if (InterChatFlow.ownsPending(binding.request(), fixture.pending.get(binding.manager()))) {
                            fixture.heartbeats++;
                        }
                    }, this);
                    InterChatFlow.toolBatch(this::cancelled, () -> true, () -> fixture.send(next), () -> {});
                });
            }, () -> {});
        }
    }

    static void bytecode() throws Exception {
        // 后续逐方法断言与行为自检一起执行，不能只用类级常量池里存在某个名字作为证据。
        InterChatToolBytecodeTest.run();
    }

    private static void check(String name, boolean condition) {
        checks++;
        if (!condition) {
            throw new AssertionError(name);
        }
    }
}
