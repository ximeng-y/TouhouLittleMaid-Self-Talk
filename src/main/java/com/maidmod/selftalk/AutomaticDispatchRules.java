package com.maidmod.selftalk;

import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.DoubleSupplier;
import java.util.function.IntSupplier;
import java.util.function.LongConsumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;

/**
 * 自话与欢迎的同步判断和状态转换。实体、配置及随机抽样由调用方在实际需要时读取，
 * 保持 tick 内的短路顺序；这里不接管事件、互聊选人或异步请求生命周期。
 */
final class AutomaticDispatchRules {
    private AutomaticDispatchRules() {
    }

    interface Prerequisites {
        boolean enabled();
        boolean managerAvailable();
        boolean aiEnabled();
        boolean siteAvailable();
        boolean personaAvailable();
        boolean ownerPresent();
        boolean sleeping();
        boolean sleepQuiet();
    }

    static boolean ready(Prerequisites gates) {
        if (!gates.enabled()) return false;
        if (!gates.managerAvailable()) return false;
        if (!gates.aiEnabled()) return false;
        if (!gates.siteAvailable()) return false;
        if (!gates.personaAvailable()) return false;
        if (!gates.ownerPresent()) return false;
        return !gates.sleeping() || !gates.sleepQuiet();
    }

    interface BusyFlags {
        boolean sleeping();
        boolean sleepQuiet();
        boolean splitting();
        boolean selfTalkPending();
        boolean interChatPending();
        boolean playerChatPending();
        boolean planning();
    }

    static boolean busy(BusyFlags flags) {
        if (flags.sleeping() && flags.sleepQuiet()) return true;
        if (flags.splitting()) return true;
        return flags.selfTalkPending() || flags.interChatPending() || flags.playerChatPending()
                || flags.planning();
    }

    interface SelfTalkAttempt {
        boolean pairLocked();
        boolean ownerOnline();
        boolean stateEnabled(boolean online);
        boolean playerEnabled();
        boolean playerNearby(boolean online);
        boolean acquireSlot();
        int retryTicks();
        void request(boolean online);
        int cooldownTicks(boolean online);
    }

    static void selfTalk(long tick, long nextTriggerTick, SelfTalkAttempt attempt,
                         LongConsumer nextTrigger) {
        if (tick < nextTriggerTick) return;
        if (attempt.pairLocked()) return;
        boolean online = attempt.ownerOnline();
        if (!attempt.stateEnabled(online)) return;
        if (!attempt.playerEnabled()) return;
        if (!attempt.playerNearby(online)) return;
        if (!attempt.acquireSlot()) {
            nextTrigger.accept(tick + attempt.retryTicks());
            return;
        }
        // 请求被吞或同步失败也施加冷却，避免每 tick 重试。
        attempt.request(online);
        nextTrigger.accept(tick + attempt.cooldownTicks(online));
    }

    interface InterChatAttempt<T> {
        boolean pairLocked();
        boolean playerNearby();
        T responder();
        boolean acquireSlot();
        int retryTicks();
        void request(T responder);
        int cooldownTicks();
    }

    /** 已通过互聊开关、冷却和发起者设置后，按原顺序选人并申请共享额度。 */
    static <T> boolean interChat(long tick, int responderRetryTicks, InterChatAttempt<T> attempt,
                                LongConsumer nextTrigger) {
        if (attempt.pairLocked() || !attempt.playerNearby()) {
            nextTrigger.accept(tick + responderRetryTicks);
            return false;
        }
        T responder = attempt.responder();
        if (responder == null) {
            nextTrigger.accept(tick + responderRetryTicks);
            return false;
        }
        if (!attempt.acquireSlot()) {
            nextTrigger.accept(tick + attempt.retryTicks());
            return false;
        }
        attempt.request(responder);
        nextTrigger.accept(tick + attempt.cooldownTicks());
        return true;
    }

    /** 没有合格候选不掷随机；仅一名候选也沿用一次原始抽样。 */
    static <T> T chooseResponder(List<T> available, DoubleSupplier random) {
        if (available.isEmpty()) return null;
        return available.get((int) (random.getAsDouble() * available.size()));
    }

    interface WelcomeAttempt {
        boolean busy();
        boolean enabled();
        boolean ownerOnline();
        int windowTicks();
        boolean playerEnabled();
        boolean acquireSlot();
        boolean trigger();
        int cooldownTicks();
    }

    /**
     * true 表示本 tick 已走欢迎分支，应结束自动触发；false 才继续顺延队列与普通自话。
     * 欢迎直接调用业务服务，不经过普通队列。
     */
    static boolean welcome(Runtime runtime, Set<UUID> welcomed, UUID owner, long tick,
                           WelcomeAttempt attempt, LongConsumer nextTrigger) {
        if (attempt.busy() || !attempt.enabled() || welcomed.contains(owner)) return false;
        Long loginTick = runtime.loginTick(owner);
        if (loginTick == null || !attempt.ownerOnline()
                || tick - loginTick > attempt.windowTicks()) return false;
        if (!attempt.playerEnabled()) return true;
        if (!attempt.acquireSlot()) return true;
        if (attempt.trigger()) {
            welcomed.add(owner);
            nextTrigger.accept(tick + attempt.cooldownTicks());
        }
        return true;
    }

    /** AABB 查询提供范围判断；只在范围内考察存活和旁观状态，不限制玩家身份。 */
    static boolean nearbyPlayer(boolean alive, BooleanSupplier spectator) {
        return alive && !spectator.getAsBoolean();
    }

    /** 玩家设置按主人 UUID 读取，与主人实体是否在线无关。 */
    static boolean playerEnabled(BooleanSupplier customization, Supplier<UUID> owner,
                                 Predicate<UUID> globalEnabled, Predicate<UUID> maidDisabled) {
        if (!customization.getAsBoolean()) return true;
        UUID ownerUuid = owner.get();
        if (ownerUuid == null) return true;
        return globalEnabled.test(ownerUuid) && !maidDisabled.test(ownerUuid);
    }

    /** Neo Level 附件的全局自话偏好：缺失即启用，读取不安装默认壳。 */
    static boolean storedSelfTalkEnabled(Map<String, Boolean> settings, UUID owner) {
        return settings.getOrDefault(owner.toString(), true);
    }

    /** Neo 单只关闭名单按条目存在判定，保留平台既有的读取口径。 */
    static boolean storedSelfTalkMaidDisabled(Map<String, Map<String, Boolean>> settings,
                                             UUID owner, UUID maid) {
        return settings.getOrDefault(owner.toString(), Map.of()).containsKey(maid.toString());
    }

    /** 欢迎不采集普通自话环境，因此不抽取、消费自话／互聊的感知事件。 */
    static <T> T selfTalkEnvironment(boolean welcome, Supplier<T> collect) {
        return welcome ? null : collect.get();
    }

    /** 自话入队口：互聊在途、排队、配对锁先于容量和忙判定。 */
    static <T> boolean submitSelfTalk(Deque<T> queue, T request, BooleanSupplier interChatPending,
                                      Predicate<T> interChat, BooleanSupplier pairLocked,
                                      IntSupplier capacity, BooleanSupplier busy, Consumer<T> dispatch) {
        if (interChatPending.getAsBoolean() || hasInterChat(queue, interChat)
                || pairLocked.getAsBoolean()) return false;
        if (queue.size() >= capacity.getAsInt()) return false;
        if (busy.getAsBoolean()) {
            queue.addLast(request);
            return true;
        }
        dispatch.accept(request);
        return true;
    }

    private static <T> boolean hasInterChat(Deque<T> queue, Predicate<T> interChat) {
        for (T request : queue) {
            if (interChat.test(request)) return true;
        }
        return false;
    }

    /** 顺延队列只在每轮仍空闲时出队；同步派发失败且未变忙时继续。 */
    static <T> void drainReady(Deque<T> queue, BooleanSupplier busy, Consumer<T> dispatch) {
        while (!busy.getAsBoolean() && !queue.isEmpty()) {
            dispatch.accept(queue.pollFirst());
        }
    }

    /** 先清队列，再释放其中各个互聊链；已经派发的请求不在该队列中。 */
    static <T> void discardQueue(Deque<T> queue, ToLongFunction<T> chainId, LongConsumer release) {
        List<Long> chains = new ArrayList<>();
        for (T request : queue) {
            long id = chainId.applyAsLong(request);
            if (id != 0 && !chains.contains(id)) chains.add(id);
        }
        queue.clear();
        for (long id : chains) release.accept(id);
    }

    /** 仅服务端主线程使用，欢迎与自话／互聊发起者的额度相互独立。 */
    static final class Runtime {
        private final Map<UUID, Long> loginTicks = new HashMap<>();
        private long lastWelcomeSecond = -1;
        private int welcomesThisSecond;
        private long nextSelfTalkTick;

        void login(UUID owner, long tick) {
            loginTicks.put(owner, tick);
        }

        Long loginTick(UUID owner) {
            return loginTicks.get(owner);
        }

        void logout(UUID owner) {
            loginTicks.remove(owner);
        }

        boolean acquireWelcome(long tick, int maximum) {
            long second = tick / 20;
            if (second != lastWelcomeSecond) {
                lastWelcomeSecond = second;
                welcomesThisSecond = 0;
            }
            if (welcomesThisSecond >= maximum) return false;
            welcomesThisSecond++;
            return true;
        }

        boolean acquireSelfTalk(long tick, IntSupplier intervalTicks) {
            if (tick < nextSelfTalkTick) return false;
            nextSelfTalkTick = tick + intervalTicks.getAsInt();
            return true;
        }

        void reset() {
            loginTicks.clear();
            lastWelcomeSecond = -1;
            welcomesThisSecond = 0;
            nextSelfTalkTick = 0;
        }
    }
}
