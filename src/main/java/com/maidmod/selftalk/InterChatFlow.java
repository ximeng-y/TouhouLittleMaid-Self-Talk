package com.maidmod.selftalk;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 互聊回调的交付与续接顺序。不持有实体、配置或全局历史，具体副作用由当前回调提供。
 */
final class InterChatFlow {
    private InterChatFlow() {
    }

    interface Delivery<M> {
        boolean cancelled();
        boolean canDeliver();
        void resetPending();
        void discardWaiting();
        M deliver();
        boolean canChain();
        boolean peerAvailable(M message);
        double probability();
        double draw();
        void next(M message);
        void end(boolean normal);
    }

    /** 普通回复已发出时，插话只禁止续接；作废或被禁言的回复只清理自身资源。 */
    static <M> void success(Delivery<M> delivery) {
        if (delivery.cancelled()) {
            delivery.discardWaiting();
            delivery.resetPending();
            delivery.end(false);
            return;
        }
        boolean allowed = delivery.canDeliver();
        delivery.resetPending();
        if (!allowed) {
            delivery.discardWaiting();
            delivery.end(false);
            return;
        }
        M message = delivery.deliver();
        if (delivery.canChain() && delivery.peerAvailable(message)) {
            double probability = delivery.probability();
            if (delivery.draw() < probability) {
                delivery.next(message);
                return;
            }
        }
        delivery.end(true);
    }

    /** 失败和空回复共用许可判定；被作废的迟到错误不能产生可见错误文本。 */
    static void failure(BooleanSupplier cancelled, Runnable showError, Runnable cleanup) {
        if (!cancelled.getAsBoolean()) {
            showError.run();
        }
        cleanup.run();
    }

    static boolean blankReply(String chatText, String ttsText) {
        return chatText.isBlank() || ttsText.isBlank();
    }

    /** 中断后的普通文本可交付，但不能再执行或续接工具批次。 */
    static void toolBatch(BooleanSupplier cancelled, BooleanSupplier canChain,
                          Runnable execute, Runnable cancel) {
        if (!cancelled.getAsBoolean() && canChain.getAsBoolean()) {
            execute.run();
        } else {
            cancel.run();
        }
    }

    /** 按原顺序惰性核对续轮资格，达到消息上限后不再读取空间或设置。 */
    static boolean eligibleForNext(int round, int maximum, BooleanSupplier playerNearby,
                                   BooleanSupplier pairNearby, BooleanSupplier sleepAllowed,
                                   BooleanSupplier enabledForMaid, BooleanSupplier stillAllowed,
                                   BooleanSupplier formalPhase) {
        return round < maximum && playerNearby.getAsBoolean() && pairNearby.getAsBoolean()
                && sleepAllowed.getAsBoolean() && enabledForMaid.getAsBoolean()
                && stillAllowed.getAsBoolean() && (round <= 1 || formalPhase.getAsBoolean());
    }

    /** 交棒保留原链与待回应消息身份，只交换本轮双方并把消息序号加一。 */
    record NextTurn<S, M>(S speaker, S peer, M messageId, String text,
                          double broadcastRange, int round, long chainId) {
    }

    static <S, M> NextTurn<S, M> nextTurn(S lastSpeaker, S nextSpeaker, M messageId,
                                        String text, double range, int round, long chainId) {
        return new NextTurn<>(nextSpeaker, lastSpeaker, messageId, text, range, round + 1, chainId);
    }

    /** 正式请求的构造参数整体绑定，工具续发继续使用这份请求副本，不从女仆的当前轮次重新取列表。 */
    record FormalBinding<S, G, Q, M>(S speaker, G manager, Q request, List<M> messages) {
    }

    /** 构造、登记和首次发送共用同一绑定；登记必须先于可能同步回调或抛错的发送。 */
    static <S, G, Q, M, C> void dispatchFormal(
            S speaker, G manager, Q request, List<M> preparedMessages,
            Function<FormalBinding<S, G, Q, M>, C> construct,
            BiConsumer<Q, C> attach, Consumer<C> send) {
        dispatchFormal(speaker, manager, request, preparedMessages, construct, callback -> {
        }, attach, send);
    }

    /** 构造后的回调可在登记和发送前补充请求上下文，避免工厂 lambda 额外捕获派发参数。 */
    static <S, G, Q, M, C> void dispatchFormal(
            S speaker, G manager, Q request, List<M> preparedMessages,
            Function<FormalBinding<S, G, Q, M>, C> construct, Consumer<C> configure,
            BiConsumer<Q, C> attach, Consumer<C> send) {
        FormalBinding<S, G, Q, M> binding =
                new FormalBinding<>(speaker, manager, request, requestMessages(preparedMessages));
        C callback = construct.apply(binding);
        configure.accept(callback);
        attach.accept(binding.request(), callback);
        send.accept(callback);
    }

    /** 工具结果只进入构造时绑定的请求列表；作废后既不写结果，也不刷新心跳。 */
    static <R> R toolResult(BooleanSupplier cancelled, java.util.function.Supplier<R> append,
                            Runnable heartbeat, R cancelledResult) {
        if (cancelled.getAsBoolean()) {
            return cancelledResult;
        }
        R result = append.get();
        heartbeat.run();
        return result;
    }

    /** 对象身份而非 equals：同一女仆的新轮不能被旧轮清理或刷新。 */
    static boolean ownsPending(Object request, Object currentRequest) {
        return request == null || currentRequest == request;
    }

    /** 每个正式回调都拥有独立列表，工具不能改写准备快照、下一轮或玩家聊天列表。 */
    static <M> List<M> requestMessages(List<M> messages) {
        return new ArrayList<>(messages);
    }

    /** 保留窗口中的原消息；身份头仅用于请求副本。 */
    static String renderHistory(Object messageId, Object speakerId, String speakerName,
                                Object receiverId, String receiverName, String text) {
        return "Inter-chat history\n"
                + "Message UUID: " + messageId + "\n"
                + "Speaker: " + speakerName + " (" + speakerId + ")\n"
                + "Receiver at the time: " + receiverName + " (" + receiverId + ")\n"
                + "Original message:\n" + text;
    }
}
