package com.maidmod.selftalk;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** 服务端线程上的链登记与释放；解锁适配口始终收到被释放链自己的编号。 */
final class InterChatChainRegistry<C> {
    private record Entry<C>(C chain, int first, int second) {
    }

    private final Map<Long, Entry<C>> chains = new HashMap<>();
    private final Map<Integer, Long> active = new HashMap<>();

    void put(long id, C chain, int first, int second) {
        chains.put(id, new Entry<>(chain, first, second));
        active.put(first, id);
        active.put(second, id);
    }

    C get(long id) {
        Entry<C> entry = chains.get(id);
        return entry == null ? null : entry.chain();
    }

    Long activeId(int maidId) {
        return active.get(maidId);
    }

    void release(long id, BiConsumer<Integer, Long> unlock, Consumer<C> detach) {
        Entry<C> entry = chains.remove(id);
        if (entry == null) {
            return;
        }
        unlock.accept(entry.first(), id);
        unlock.accept(entry.second(), id);
        detach.accept(entry.chain());
        clearActive(entry.first(), id);
        clearActive(entry.second(), id);
    }

    private void clearActive(int maidId, long chainId) {
        Long current = active.get(maidId);
        if (current != null && current == chainId) {
            active.remove(maidId);
        }
    }

    void clear() {
        chains.clear();
        active.clear();
    }

    int size() {
        return chains.size();
    }
}
