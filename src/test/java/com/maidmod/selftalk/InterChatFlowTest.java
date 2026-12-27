package com.maidmod.selftalk;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * 独立 main：直接驱动生产共用的交付、续轮资格、工具写回和链登记，不加载实体或模型。
 * 假适配口只记录副作用，不重新实现概率、消息上限、请求身份或终态决策。
 * 工具绑定另由生产正式派发入口及方法内字节码联合核对；不运行 Minecraft 空间查询、
 * Dispatcher 发起闸门、TLM 工具执行器及上屏/TTS。
 */
public final class InterChatFlowTest {
    private static int checks;

    private InterChatFlowTest() {
    }

    public static void main(String[] args) throws Exception {
        probabilityAndMessageLimit();
        lostEligibility();
        ownerInterruption();
        terminalAndLateCallbacks();
        toolResultsStayInTheirRequest();
        releaseKeepsNewChain();
        historyPreservesIdentity();
        nextTurnPreservesOwnership();
        pauseGating();
        InterChatToolBindingTest.bytecode();
        System.out.println("InterChatFlowTest: all " + checks + " checks passed");
    }

    private static void probabilityAndMessageLimit() {
        Pair zero = new Pair(0, 3);
        zero.run();
        check("0% 仅交付 A1", zero.visible.equals(List.of("A1")));
        check("0% B 没有请求", zero.responderRequests == 0);
        check("0% 只抽一次且释放双方", zero.draws == 1 && zero.registry.size() == 0
                && zero.unlocks.equals(List.of("10:1", "20:1")));

        for (int maximum : List.of(1, 2, 3, 6)) {
            Pair all = new Pair(1, maximum);
            all.sample = Math.nextDown(1.0);
            all.run();
            List<String> expected = new ArrayList<>();
            for (int i = 1; i <= maximum; i++) {
                expected.add((i % 2 == 1 ? "A" : "B") + i);
            }
            check("100% 上限 " + maximum + " 按消息条数轮流", all.visible.equals(expected));
            check("100% 续接请求数 " + maximum, all.responderRequests == maximum - 1);
            check("100% 完成释放 " + maximum, all.registry.size() == 0);
            check("双方获得同一消息身份 " + maximum, all.windows.get(10).equals(all.windows.get(20)));
        }
        Pair edge = new Pair(0.5, 3);
        edge.sample = 0.5;
        edge.run();
        check("抽样等于概率不续接", edge.visible.equals(List.of("A1")));
    }

    private static void lostEligibility() {
        // 每一项均由生产谓词短路，不在测试适配口重新写资格表达式。
        for (int failed = 0; failed < 5; failed++) {
            Pair pair = new Pair(1, 3);
            pair.eligible[failed] = false;
            pair.run();
            check("续接资格丢失 " + failed + " 后 B 不派发", pair.visible.equals(List.of("A1"))
                    && pair.responderRequests == 0 && pair.registry.size() == 0);
        }
        Pair noPeer = new Pair(1, 3);
        noPeer.peerAvailable = false;
        noPeer.run();
        check("搭档死亡或不可用不抽概率", noPeer.draws == 0 && noPeer.responderRequests == 0);

        Pair drift = new Pair(1, 4);
        drift.formalPhase = false;
        drift.run();
        check("首次交接不要求 B 已发正式请求", drift.visible.equals(List.of("A1", "B2")));
        check("第 3 条前校验上一正式阶段", drift.responderRequests == 1 && drift.registry.size() == 0);

        BooleanSupplier unexpected = () -> { throw new AssertionError("上限后不应查询资格"); };
        check("达到上限惰性停止", !InterChatFlow.eligibleForNext(3, 3, unexpected, unexpected,
                unexpected, unexpected, unexpected, unexpected));
    }

    private static void ownerInterruption() {
        Pair target = new Pair(1, 3);
        target.suppressed = 10;
        target.interrupted = true;
        target.run();
        check("插话目标不交付也不续接", target.visible.isEmpty() && target.draws == 0);
        check("插话目标仅清本请求气泡", target.discarded.equals(List.of("A1")));

        Pair passive = new Pair(1, 3);
        passive.suppressed = 20;
        passive.interrupted = true;
        passive.run();
        check("另一方已发出的普通回复照常交付", passive.visible.equals(List.of("A1")));
        check("中断不抽概率也不续轮", passive.draws == 0 && passive.responderRequests == 0);
        check("被插话的接收方不补窗口", passive.windows.get(20).isEmpty()
                && passive.windows.get(10).size() == 1);
    }

    private static void terminalAndLateCallbacks() {
        Pair failed = new Pair(1, 3);
        Round failure = failed.queue.remove();
        failure.fail();
        check("失败只有一条错误，无普通交付或续接", failed.errors == 1 && failed.visible.isEmpty()
                && failed.responderRequests == 0 && failed.registry.size() == 0);
        check("失败清气泡和 pending", failed.discarded.equals(List.of("A1")) && failed.pending.isEmpty());

        for (String[] texts : List.of(new String[]{" ", "tts"}, new String[]{"text", "\n"},
                new String[]{"", ""})) {
            Pair empty = new Pair(1, 3);
            Round round = empty.queue.remove();
            if (InterChatFlow.blankReply(texts[0], texts[1])) {
                round.fail();
            } else {
                InterChatFlow.success(round);
            }
            check("空白回复按失败结束", empty.errors == 1 && empty.visible.isEmpty()
                    && empty.registry.size() == 0);
        }
        check("非空文字与语音可交付", !InterChatFlow.blankReply("text", "tts"));

        Pair late = new Pair(1, 3);
        Round expired = late.queue.remove();
        expired.token.invalidate(); // 使用生产令牌的单请求过期口，不等待真实时钟或 Handler。
        expired.cleanup();
        Object newRequest = new Object();
        late.pending.put(10, newRequest);
        late.registry.put(2, new Object(), 10, 20);
        late.unlocks.clear();
        InterChatFlow.success(expired);
        expired.fail();
        check("迟到成功与失败均沉默", late.visible.isEmpty() && late.errors == 0 && late.draws == 0);
        check("迟到清理不清新请求 pending", late.pending.get(10) == newRequest);
        check("过期旧链不再次调用解锁", late.unlocks.isEmpty() && late.registry.get(2) != null);
        Round fresh = new Round(late, 10, 20, 1);
        check("同女仆新请求令牌不被旧轮超时影响", !fresh.cancelled());
    }

    private static void toolResultsStayInTheirRequest() {
        InterChatToolBindingTest.behavior();
        int[] calls = {0, 0};
        InterChatFlow.toolBatch(() -> false, () -> true, () -> calls[0]++, () -> calls[1]++);
        InterChatFlow.toolBatch(() -> false, () -> false, () -> calls[0]++, () -> calls[1]++);
        InterChatFlow.toolBatch(() -> true, () -> true, () -> calls[0]++, () -> calls[1]++);
        check("合法工具执行一次，中断/作废只取消", calls[0] == 1 && calls[1] == 2);
        Object equalButDifferent = new String("same");
        Object current = new String("same");
        check("pending 只按对象身份，不用 equals", !InterChatFlow.ownsPending(equalButDifferent, current));
        check("原请求拥有自己的 pending", InterChatFlow.ownsPending(current, current));
    }

    private static void releaseKeepsNewChain() {
        InterChatChainRegistry<Object> registry = new InterChatChainRegistry<>();
        Object old = new Object();
        Object fresh = new Object();
        List<String> unlocks = new ArrayList<>();
        List<Object> detached = new ArrayList<>();
        registry.put(100, old, 10, 20);
        registry.put(101, fresh, 10, 20);
        registry.release(100, (maid, chain) -> unlocks.add(maid + ":" + chain), detached::add);
        check("释放旧链只传旧链身份给解锁口", unlocks.equals(List.of("10:100", "20:100")));
        check("只解除旧链请求持有", detached.equals(List.of(old)));
        check("双方新链映射完整保留", registry.activeId(10) == 101 && registry.activeId(20) == 101
                && registry.get(101) == fresh);
        registry.release(100, (maid, chain) -> { throw new AssertionError("重复旧链解锁"); }, detached::add);
        check("旧链释放幂等", detached.size() == 1 && registry.size() == 1);
        registry.release(101, (maid, chain) -> unlocks.add(maid + ":" + chain), detached::add);
        check("新链正常释放双方", registry.size() == 0 && registry.activeId(10) == null
                && registry.activeId(20) == null && detached.equals(List.of(old, fresh)));
    }

    private static void historyPreservesIdentity() {
        UUID id = UUID.fromString("11111111-1111-1111-1111-111111111111");
        String rendered = InterChatFlow.renderHistory(id, "A-uuid", "A", "B-uuid", "B", "same text");
        check("请求历史保留消息和双方身份", rendered.equals("Inter-chat history\nMessage UUID: " + id
                + "\nSpeaker: A (A-uuid)\nReceiver at the time: B (B-uuid)\nOriginal message:\nsame text"));
        String reversed = InterChatFlow.renderHistory(UUID.fromString("22222222-2222-2222-2222-222222222222"),
                "B-uuid", "B", "A-uuid", "A", "same text");
        check("相同正文不能替代不同消息/说话人身份", !rendered.equals(reversed)
                && reversed.contains("Speaker: B (B-uuid)"));
    }

    private static void nextTurnPreservesOwnership() {
        UUID messageId = UUID.fromString("33333333-3333-3333-3333-333333333333");
        InterChatFlow.NextTurn<Integer, UUID> next = InterChatFlow.nextTurn(10, 20, messageId,
                "A1", 12.5, 1, 4321);
        check("交棒把 B 设为说话人，A 为对端", next.speaker() == 20 && next.peer() == 10);
        check("续接沿用原消息身份、链编号和广播范围", next.messageId() == messageId
                && next.chainId() == 4321 && next.broadcastRange() == 12.5 && next.text().equals("A1"));
        check("续接按消息序号加一", next.round() == 2);
    }

    private static void pauseGating() {
        // B 暂停且不允许打断：A1 照常交付并写入双方窗口，B 不发请求也不抽样，链与对锁正常释放
        Pair blocked = new Pair(1, 3);
        blocked.pauseB.pause(300, false);
        blocked.run();
        check("暂停不可打断：A1 正常可见并入双方窗口",
                blocked.visible.equals(List.of("A1"))
                        && blocked.windows.get(10).size() == 1
                        && blocked.windows.get(20).size() == 1);
        check("暂停不可打断：不抽概率、不发回应、链与双方锁释放",
                blocked.draws == 0 && blocked.responderRequests == 0
                        && blocked.registry.size() == 0
                        && blocked.unlocks.equals(List.of("10:1", "20:1")));

        // A1 交付阶段 A 暂停自己且不允许打断：B2 仍正常回应，再轮 A 时归档后停止
        Pair selfPaused = new Pair(1, 4);
        selfPaused.duringDelivery = () -> {
            selfPaused.pauseA.pause(300, false);
            selfPaused.duringDelivery = () -> {};
        };
        selfPaused.run();
        check("交付阶段暂停自己不提前阻断对方回应",
                selfPaused.visible.equals(List.of("A1", "B2"))
                        && selfPaused.responderRequests == 1);
        check("轮到暂停自己且不可打断时归档后停止",
                selfPaused.windows.get(10).size() == 2 && selfPaused.windows.get(20).size() == 2
                        && selfPaused.draws == 1 && selfPaused.registry.size() == 0
                        && selfPaused.unlocks.equals(List.of("10:1", "20:1")));

        // B 暂停但允许打断：沿用原概率与链轮数，回应不恢复也不重置暂停
        Pair baseline = new Pair(1, 3);
        baseline.run();
        Pair interruptible = new Pair(1, 3);
        interruptible.pauseB.pause(300, true);
        int remainingBefore = interruptible.pauseB.remainingPauseTicks();
        interruptible.run();
        check("暂停允许打断：沿用原概率与链轮数",
                interruptible.visible.equals(baseline.visible)
                        && interruptible.responderRequests == baseline.responderRequests
                        && interruptible.draws == baseline.draws);
        check("互聊回应不恢复或重置暂停",
                interruptible.pauseB.isPaused()
                        && interruptible.pauseB.remainingPauseTicks() == remainingBefore
                        && interruptible.pauseB.allowNonOwnerInterrupt());
    }

    private record Message(UUID id, int speaker, int receiver, String text) {
    }

    /** 只记录生产接口发出的请求、窗口写入和清理调用。 */
    private static final class Pair {
        final InterChatChainRegistry<Object> registry = new InterChatChainRegistry<>();
        final Map<Integer, Object> pending = new HashMap<>();
        final Map<Integer, List<Message>> windows = new HashMap<>();
        final Map<Integer, SelfTalkRequestToken.Generation> generations = new HashMap<>();
        final List<String> playerMessages = new ArrayList<>(List.of("player-context"));
        final Deque<Round> queue = new ArrayDeque<>();
        final List<String> visible = new ArrayList<>();
        final List<String> discarded = new ArrayList<>();
        final List<String> unlocks = new ArrayList<>();
        final MaidSelfTalkPauseState pauseA = new MaidSelfTalkPauseState();
        final MaidSelfTalkPauseState pauseB = new MaidSelfTalkPauseState();
        final boolean[] eligible = {true, true, true, true, true};
        final double probability;
        final int maximum;
        double sample;
        int draws;
        int responderRequests;
        int errors;
        int heartbeats;
        int suppressed = -1;
        boolean interrupted;
        boolean peerAvailable = true;
        boolean formalPhase = true;
        Runnable duringDelivery = () -> {};

        MaidSelfTalkPauseState pauseOf(int maid) {
            return maid == 10 ? pauseA : pauseB;
        }

        Pair(double probability, int maximum) {
            this.probability = probability;
            this.maximum = maximum;
            registry.put(1, new Object(), 10, 20);
            windows.put(10, new ArrayList<>());
            windows.put(20, new ArrayList<>());
            queue.add(new Round(this, 10, 20, 1));
        }

        void run() {
            int guard = 0;
            while (!queue.isEmpty()) {
                if (++guard > 20) {
                    throw new AssertionError("消息上限失效");
                }
                InterChatFlow.success(queue.remove());
            }
        }
    }

    private static final class Round implements InterChatFlow.Delivery<Message> {
        final Pair pair;
        final int speaker;
        final int receiver;
        final int number;
        final Object request = new Object();
        final SelfTalkRequestToken token;
        boolean cancelled;

        Round(Pair pair, int speaker, int receiver, int number) {
            this.pair = pair;
            this.speaker = speaker;
            this.receiver = receiver;
            this.number = number;
            token = SelfTalkRequestToken.withGeneration(speaker,
                    pair.generations.computeIfAbsent(speaker, ignored -> new SelfTalkRequestToken.Generation()));
            pair.pending.put(speaker, request);
        }

        String label() { return (speaker == 10 ? "A" : "B") + number; }
        public boolean cancelled() { return cancelled || !token.isValid(); }
        public boolean canDeliver() { return pair.suppressed != speaker; }
        public void resetPending() {
            if (InterChatFlow.ownsPending(request, pair.pending.get(speaker))) {
                pair.pending.remove(speaker);
            }
        }
        public void discardWaiting() { pair.discarded.add(label()); }
        public Message deliver() {
            Message message = new Message(UUID.randomUUID(), speaker, receiver, label());
            pair.visible.add(label());
            pair.windows.get(speaker).add(message);
            if (pair.suppressed != receiver) {
                pair.windows.get(receiver).add(message);
            }
            pair.duringDelivery.run();
            return message;
        }
        public boolean canChain() { return !pair.interrupted; }
        public boolean peerAvailable(Message message) {
            return message != null && pair.peerAvailable
                    && pair.pauseOf(receiver).allowsSpeak(true);
        }
        public double probability() { return pair.probability; }
        public double draw() { pair.draws++; return pair.sample; }
        public void next(Message message) {
            if (InterChatFlow.eligibleForNext(number, pair.maximum,
                    () -> pair.eligible[0], () -> pair.eligible[1], () -> pair.eligible[2],
                    () -> pair.eligible[3], () -> pair.eligible[4], () -> pair.formalPhase)) {
                pair.responderRequests++;
                InterChatFlow.NextTurn<Integer, UUID> next = InterChatFlow.nextTurn(message.speaker(),
                        message.receiver(), message.id(), message.text(), 12.5, number, 1);
                pair.queue.add(new Round(pair, next.speaker(), next.peer(), next.round()));
            } else {
                end(false);
            }
        }
        public void end(boolean normal) {
            pair.registry.release(1, (maid, chain) -> pair.unlocks.add(maid + ":" + chain), ignored -> {});
        }
        void cleanup() { discardWaiting(); resetPending(); end(false); }
        void fail() { InterChatFlow.failure(this::cancelled, () -> pair.errors++, this::cleanup); }
    }

    private static void check(String name, boolean condition) {
        checks++;
        if (!condition) {
            throw new AssertionError(name);
        }
    }
}
