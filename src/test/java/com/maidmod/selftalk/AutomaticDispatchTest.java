package com.maidmod.selftalk;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 自话与欢迎的确定性业务自检，无测试框架依赖。
 * 调用 tick、dispatcher 和服务实际共用的判断／转换，记录受理对象、队列、冷却和抽样次数。
 * 不创建 MinecraftServer 或 EntityMaid；事件接线、真实 AABB 查询、异步派发与世界磁盘保存
 * 不由本自检证明。Neo NBT 往返调用 Level 附件注册使用的同一份纯 codec。
 */
public final class AutomaticDispatchTest {
    private static final UUID OWNER = new UUID(0, 1);
    private static final UUID OTHER_OWNER = new UUID(0, 2);
    private static final UUID MAID = new UUID(0, 3);
    private static int checks;

    private AutomaticDispatchTest() {
    }

    public static void main(String[] args) {
        group("前置门与短路顺序", AutomaticDispatchTest::prerequisites);
        group("在线／离线、附近玩家、持久设置", AutomaticDispatchTest::statesAndSettings);
        group("共享额度、冷却、随机消耗", AutomaticDispatchTest::selfTalkLimits);
        group("忙、队满、互聊冲突和顺延", AutomaticDispatchTest::queueRules);
        group("互聊发起前置与两类发起者限流", AutomaticDispatchTest::interChatInitiation);
        group("欢迎窗口、忙睡及受理语义", AutomaticDispatchTest::welcomeRules);
        group("多女仆、退出再登、额度隔离", AutomaticDispatchTest::welcomeSessions);
        group("欢迎不消费感知事件", AutomaticDispatchTest::environmentConsumption);
        group("关闭／停止的未派发状态", AutomaticDispatchTest::discardAndReset);
        System.out.println("AutomaticDispatchTest: " + checks + " checks passed");
    }

    private static void group(String name, Runnable test) {
        int before = checks;
        test.run();
        System.out.println(name + ": " + (checks - before) + " checks passed");
    }

    private static void check(String name, boolean value) {
        checks++;
        if (!value) throw new AssertionError(name);
    }

    private static void prerequisites() {
        for (int rejected = 0; rejected < 6; rejected++) {
            Fixture fixture = new Fixture();
            fixture.gates.rejected = rejected;
            fixture.selfTick(100);
            fixture.welcomeTick(100);
            check("前置条件 " + rejected + " 不发请求", fixture.sent.isEmpty());
            check("前置条件 " + rejected + " 不掷随机", fixture.randomDraws == 0);
            check("前置条件 " + rejected + " 只读取到拒绝位置",
                    fixture.gates.reads.equals(expectedGateReads(rejected)));
        }
        Fixture sleeping = new Fixture();
        sleeping.gates.sleeping = true;
        sleeping.selfTick(100);
        sleeping.welcomeTick(100);
        check("睡觉安静同时阻断欢迎和自话", sleeping.sent.isEmpty() && sleeping.randomDraws == 0);
        sleeping.gates.quiet = false;
        sleeping.selfTick(100);
        check("睡觉允许说话时自话可派发", sleeping.sent.size() == 1);
        Fixture awake = new Fixture();
        awake.selfTick(100);
        check("醒着时不读取睡觉安静设置", !awake.gates.reads.contains("quiet"));
        check("前置判断放行后真正派发给当前女仆", awake.sent.get(0).maid().equals(MAID));
    }

    private static List<String> expectedGateReads(int rejected) {
        List<String> names = List.of("enabled", "manager", "ai", "site", "persona", "owner");
        List<String> expected = new ArrayList<>(names.subList(0, rejected + 1));
        expected.addAll(names.subList(0, rejected + 1));
        return expected;
    }

    private static void statesAndSettings() {
        for (boolean online : List.of(true, false)) {
            Fixture fixture = new Fixture();
            fixture.online = online;
            fixture.selfTick(100);
            check("两态均向附近有玩家的女仆派发", fixture.sent.size() == 1);
            Request request = fixture.sent.get(0);
            check("正确选取态的保留数和广播范围",
                    request.keep() == (online ? 3 : 7) && request.range() == (online ? 10 : 30));
            check("正确选取态冷却", fixture.nextTick == 100 + (online ? 400 : 800));
            fixture = new Fixture();
            fixture.online = online;
            fixture.onlineEnabled = !online;
            fixture.offlineEnabled = online;
            fixture.selfTick(100);
            check("只检查当前态开关", fixture.sent.isEmpty() && fixture.nearbyReads == 0);
            for (PlayerInput player : List.of(
                    new PlayerInput(true, false, false),
                    new PlayerInput(false, false, true),
                    new PlayerInput(true, true, true))) {
                fixture = new Fixture();
                fixture.online = online;
                fixture.players = List.of(player);
                fixture.selfTick(100);
                check("范围外、死亡、旁观者均不触发", fixture.sent.isEmpty() && fixture.randomDraws == 0);
            }
            // 玩家身份没有作为附近判定输入，在线主人远处／离线主人均可由其他玩家满足条件。
            fixture = new Fixture();
            fixture.online = online;
            fixture.players = List.of(new PlayerInput(true, false, true));
            fixture.selfTick(100);
            check("附近存活非旁观的其他玩家可触发", fixture.sent.size() == 1);
            fixture = new Fixture();
            fixture.online = online;
            fixture.players = List.of();
            fixture.selfTick(100);
            check("主人在线不替代女仆附近玩家条件", fixture.sent.isEmpty());

            fixture = new Fixture();
            fixture.online = online;
            fixture.settings.disabled(OWNER, MAID, true);
            fixture.settings.reload();
            fixture.selfTick(100);
            check("两态均服从存档往返后的单只关闭设置", fixture.sent.isEmpty());
            fixture.customization = false;
            fixture.selfTick(101);
            check("管理员关闭定制时偏好暂不生效", fixture.sent.size() == 1);
            fixture.customization = true;
            fixture.nextTick = 0;
            fixture.selfTick(1000);
            check("恢复定制后存档偏好仍生效", fixture.sent.size() == 1);

            fixture = new Fixture();
            fixture.online = online;
            fixture.settings.global(OWNER, false);
            fixture.settings.reload();
            fixture.selfTick(100);
            check("两态均服从存档往返后的玩家全局关闭", fixture.sent.isEmpty());
        }
        check("死亡玩家短路，不读取旁观状态", !AutomaticDispatchRules.nearbyPlayer(false, () -> {
            throw new AssertionError("死亡玩家仍读取了旁观状态");
        }));
        check("管理员关闭定制不读主人或存档", AutomaticDispatchRules.playerEnabled(() -> false, () -> {
            throw new AssertionError("管理员关闭定制仍读取主人");
        }, uuid -> unreachable(), uuid -> unreachable()));
        check("无主人时设置入口沿用默认值", AutomaticDispatchRules.playerEnabled(() -> true, () -> null,
                uuid -> unreachable(), uuid -> unreachable()));
        check("玩家全局关闭先于单只读取", !AutomaticDispatchRules.playerEnabled(() -> true, () -> OWNER,
                uuid -> false, uuid -> unreachable()));
    }

    private static boolean unreachable() {
        throw new AssertionError("不应读取后续条件");
    }

    private static void selfTalkLimits() {
        Fixture fixture = new Fixture();
        fixture.nextTick = 101;
        fixture.selfTick(100);
        check("冷却期间不查询锁、不抽样、不发", fixture.lockReads == 0
                && fixture.randomDraws == 0 && fixture.sent.isEmpty());
        fixture.selfTick(101);
        check("冷却截止 tick 即可触发", fixture.sent.size() == 1);
        fixture.selfTick(102);
        check("冷却期间不重复发", fixture.sent.size() == 1 && fixture.randomDraws == 2);

        AutomaticDispatchRules.Runtime runtime = new AutomaticDispatchRules.Runtime();
        int[] draws = {0};
        check("互聊发起者可取得共享额度", runtime.acquireSelfTalk(100, () -> { draws[0]++; return 160; }));
        fixture = new Fixture(runtime);
        fixture.selfTick(100);
        check("共享额度未放行不发也不入队", fixture.sent.isEmpty() && fixture.queue.isEmpty());
        check("限流只抽退避，不抽额度间隔和正常冷却", fixture.randomDraws == 1 && fixture.nextTick == 260);
        check("共享额度拒绝不再次消耗间隔随机", !runtime.acquireSelfTalk(259, () -> { draws[0]++; return 160; })
                && draws[0] == 1);
        fixture.selfTick(260);
        check("共享额度和退避边界均到期可发", fixture.sent.size() == 1 && fixture.randomDraws == 3);

        fixture = new Fixture();
        fixture.pairLock = true;
        fixture.selfTick(100);
        check("对锁先于额度、附近检查和冷却抽样", fixture.sent.isEmpty() && fixture.randomDraws == 0
                && fixture.nearbyReads == 0 && fixture.nextTick == 0);
    }

    private static void queueRules() {
        Fixture fixture = new Fixture();
        fixture.state.selfTalkPending = true;
        fixture.selfTick(100);
        check("忙时自话受理入普通队列", fixture.queue.size() == 1 && fixture.sent.isEmpty());
        check("忙时仍施加正常冷却", fixture.nextTick == 500 && fixture.randomDraws == 2);
        AutomaticDispatchRules.drainReady(fixture.queue, () -> true, fixture.sent::add);
        check("仍忙不出队", fixture.queue.size() == 1);
        AutomaticDispatchRules.drainReady(fixture.queue, () -> false, fixture.sent::add);
        check("醒闲后只派发积压的一次", fixture.queue.isEmpty() && fixture.sent.size() == 1);

        fixture = new Fixture();
        fixture.capacity = 0;
        fixture.selfTick(100);
        check("队满即使空闲也丢弃，并仍冷却", fixture.sent.isEmpty()
                && fixture.queue.isEmpty() && fixture.nextTick == 500);
        check("入队口队满后不读取忙", fixture.busyReads == 0);
        fixture = new Fixture();
        fixture.state.interChatPending = true;
        fixture.selfTick(100);
        check("互聊在途吞自话但施加冷却", fixture.sent.isEmpty() && fixture.nextTick == 500);
        check("互聊在途在入队口短路锁查询", fixture.lockReads == 1 && fixture.busyReads == 0);
        fixture = new Fixture();
        fixture.queue.add(new Request(OTHER_OWNER, 0, 0, true, 9));
        fixture.selfTick(100);
        check("互聊排队优先，保留原队列", fixture.queue.size() == 1
                && fixture.queue.peekFirst().interChat() && fixture.sent.isEmpty() && fixture.nextTick == 500);
        fixture = new Fixture();
        fixture.lockOnSubmit = true;
        fixture.selfTick(100);
        check("派发口复核新对锁后丢弃并冷却", fixture.sent.isEmpty() && fixture.nextTick == 500);

        Deque<Request> queue = new ArrayDeque<>();
        Request first = new Request(MAID, 1, 1, false, 0);
        Request second = new Request(OTHER_OWNER, 1, 1, false, 0);
        queue.add(first);
        queue.add(second);
        List<Request> sent = new ArrayList<>();
        boolean[] busy = {false};
        AutomaticDispatchRules.drainReady(queue, () -> busy[0], request -> {
            sent.add(request);
            busy[0] = true;
        });
        check("出队后变忙停止，保留下一条", sent.equals(List.of(first))
                && queue.size() == 1 && queue.peekFirst() == second);
        busy[0] = false;
        AutomaticDispatchRules.drainReady(queue, () -> busy[0], sent::add);
        check("恢复空闲按 FIFO 继续", sent.equals(List.of(first, second)) && queue.isEmpty());
        // 同步业务派发失败仍视作 dispatcher 受理，handler 依旧冷却。
        fixture = new Fixture();
        fixture.dropAtDispatch = true;
        fixture.selfTick(100);
        check("同步派发失败不形成重试风暴", fixture.sent.isEmpty() && fixture.nextTick == 500);
    }

    private static void welcomeRules() {
        for (int busyKind = 0; busyKind < 5; busyKind++) {
            Fixture blocked = new Fixture();
            switch (busyKind) {
                case 0 -> blocked.state.selfTalkPending = true;
                case 1 -> blocked.state.interChatPending = true;
                case 2 -> new PlayerChatRequest(blocked.state.playerChats).dispatchReturned(100);
                case 3 -> blocked.state.registerPlan(100, () -> { }, false);
                case 4 -> blocked.splitting = true;
                default -> throw new AssertionError();
            }
            check("各类在途忙均不欢迎 " + busyKind, !blocked.welcomeTick(100)
                    && blocked.sent.isEmpty() && blocked.queue.isEmpty() && blocked.randomDraws == 0);
            blocked.state.selfTalkPending = false;
            blocked.state.interChatPending = false;
            blocked.state.playerChats.reset();
            blocked.state.cancelAllPlans();
            blocked.splitting = false;
            check("忙解除后窗口内可欢迎 " + busyKind, blocked.welcomeTick(101) && blocked.sent.size() == 1);
        }
        Fixture fixture = new Fixture();
        fixture.online = false;
        check("主人离线不走欢迎分支", !fixture.welcomeTick(100) && fixture.sent.isEmpty());
        fixture.online = true;
        fixture.runtime.logout(OWNER);
        check("没有登录窗口不欢迎", !fixture.welcomeTick(100));
        fixture.runtime.login(OWNER, 100);
        fixture.state.selfTalkPending = true;
        check("忙时不受理、不标记、不入队", !fixture.welcomeTick(100)
                && fixture.welcomed.isEmpty() && fixture.queue.isEmpty() && fixture.randomDraws == 0);
        fixture.state.selfTalkPending = false;
        fixture.gates.sleeping = true;
        check("窗口内睡觉安静不欢迎", !fixture.welcomeTick(101) && fixture.sent.isEmpty());
        fixture.gates.sleeping = false;
        fixture.players = List.of();
        check("醒来且附近无人仍可欢迎", fixture.welcomeTick(102) && fixture.sent.size() == 1);
        check("欢迎不查询附近、不进队列", fixture.nearbyReads == 0 && fixture.queue.isEmpty());

        fixture = new Fixture();
        fixture.triggerAccepted = false;
        check("当场未受理仍结束本 tick 自动触发", fixture.welcomeTick(100));
        check("未受理不标记不加冷却不掷随机", fixture.welcomed.isEmpty()
                && fixture.nextTick == 0 && fixture.randomDraws == 0);
        fixture.triggerAccepted = true;
        check("同秒额度已用，不补发不标记", fixture.welcomeTick(101) && fixture.triggerCalls == 1
                && fixture.welcomed.isEmpty());
        check("窗口内下一秒可重新受理", fixture.welcomeTick(120)
                && fixture.triggerCalls == 2 && fixture.welcomed.contains(OWNER));
        check("受理后使用在线态冷却", fixture.nextTick == 520 && fixture.randomDraws == 1);
        // 后续模型失败不会删除受理标记：欢迎判断不接受模型回复结果。
        fixture.sent.clear();
        check("受理后即使没有成功回复也不受理第二次", !fixture.welcomeTick(121)
                && fixture.triggerCalls == 2);

        fixture = new Fixture();
        fixture.welcomeEnabled = false;
        check("欢迎关闭不读取在线与窗口条件", !fixture.welcomeTick(100) && fixture.ownerReads == 0);
        fixture = new Fixture();
        fixture.settings.disabled(OWNER, MAID, true);
        fixture.settings.reload();
        check("欢迎服从持久单只开关且结束当前自动触发", fixture.welcomeTick(100)
                && fixture.triggerCalls == 0 && fixture.randomDraws == 0);
        fixture.settings.disabled(OWNER, MAID, false);
        check("窗口内恢复设置可立即欢迎", fixture.welcomeTick(101) && fixture.triggerCalls == 1);

        fixture = new Fixture();
        check("窗口截止 tick 仍可欢迎", fixture.welcomeTick(300) && fixture.sent.size() == 1);
        fixture = new Fixture();
        check("截止下一个 tick 放弃，不消耗额度或随机", !fixture.welcomeTick(301)
                && fixture.sent.isEmpty() && fixture.randomDraws == 0);
        fixture = new Fixture();
        fixture.gates.sleeping = true;
        fixture.welcomeTick(300);
        fixture.gates.sleeping = false;
        check("睡过窗口后不补欢迎", !fixture.welcomeTick(301) && fixture.sent.isEmpty());
    }

    private static void welcomeSessions() {
        AutomaticDispatchRules.Runtime runtime = new AutomaticDispatchRules.Runtime();
        Fixture first = new Fixture(runtime);
        Fixture second = new Fixture(runtime);
        second.maid = new UUID(0, 4);
        first.welcomeMaximum = second.welcomeMaximum = 2;
        first.welcomeTick(100);
        second.welcomeTick(100);
        check("同次登录每只女仆均可独立受理", first.sent.size() == 1 && second.sent.size() == 1
                && !first.sent.get(0).maid().equals(second.sent.get(0).maid()));
        check("每只最多受理一次而非全服一次", !first.welcomeTick(120) && !second.welcomeTick(120));

        // 退出事件的实际标记清理入口（不伪造 PlayerLoggedOutEvent）。
        SelfTalkState.State firstState = SelfTalkState.get(-91001);
        SelfTalkState.State secondState = SelfTalkState.get(-91002);
        firstState.welcomedPlayers.addAll(Set.of(OWNER, OTHER_OWNER));
        secondState.welcomedPlayers.add(OWNER);
        runtime.logout(OWNER);
        SelfTalkState.removeWelcomeForPlayer(OWNER);
        check("登出清登录 tick 和所有女仆该主人的标记", runtime.loginTick(OWNER) == null
                && !firstState.welcomedPlayers.contains(OWNER) && !secondState.welcomedPlayers.contains(OWNER));
        check("登出不影响其他主人标记", firstState.welcomedPlayers.contains(OTHER_OWNER));
        first.welcomed = firstState.welcomedPlayers;
        second.welcomed = secondState.welcomedPlayers;
        first.online = second.online = false;
        check("退出后窗口不再受理", !first.welcomeTick(121));
        runtime.login(OWNER, 200);
        first.online = second.online = true;
        check("再次登录重新欢迎", first.welcomeTick(200) && second.welcomeTick(200)
                && first.sent.size() == 2 && second.sent.size() == 2);
        SelfTalkState.remove(-91001);
        SelfTalkState.remove(-91002);

        runtime = new AutomaticDispatchRules.Runtime();
        Fixture fixture = new Fixture(runtime);
        fixture.welcomeTick(100);
        fixture.nextTick = 0;
        fixture.selfTick(100);
        check("欢迎额度不占自话额度", fixture.sent.size() == 2);
        fixture = new Fixture(new AutomaticDispatchRules.Runtime());
        fixture.selfTick(100);
        fixture.welcomeTick(100);
        check("自话额度不占欢迎额度且欢迎不受自话冷却", fixture.sent.size() == 2);
        runtime = new AutomaticDispatchRules.Runtime();
        check("欢迎秒额度首次放行", runtime.acquireWelcome(19, 1));
        check("同秒第二次拒绝", !runtime.acquireWelcome(19, 1));
        check("20 tick 进入新秒重新放行", runtime.acquireWelcome(20, 1));
        check("另一调用者也服从同秒全服额度", !runtime.acquireWelcome(20, 1));
    }

    private static void environmentConsumption() {
        SelfTalkEventBuffer events = new SelfTalkEventBuffer();
        SelfTalkEventBuffer.Event event = new SelfTalkEventBuffer.Event(SelfTalkEventBuffer.Kind.SELF_REVIVED,
                100, MAID, null, null, new SelfTalkEventBuffer.ReviveFact());
        check("感知缓冲成功放入事实", events.append(event, 10, 1000));
        int[] collections = {0};
        Object welcome = AutomaticDispatchRules.selfTalkEnvironment(true, () -> {
            collections[0]++;
            return events.drain(101, 10, 1000);
        });
        check("欢迎不执行普通环境采集", welcome == null && collections[0] == 0);
        List<SelfTalkEventBuffer.Event> ordinary = AutomaticDispatchRules.selfTalkEnvironment(false, () -> {
            collections[0]++;
            return events.drain(102, 10, 1000);
        });
        check("欢迎之后普通自话仍能消费原事实", ordinary.equals(List.of(event)) && collections[0] == 1);
        check("普通采集确实消费缓冲，非假采集", events.drain(103, 10, 1000).isEmpty());
    }

    private static void discardAndReset() {
        Fixture fixture = new Fixture();
        fixture.state.selfTalkPending = true;
        fixture.selfTick(100);
        check("关闭前确实存在尚未派发请求", fixture.queue.size() == 1 && fixture.sent.isEmpty());
        fixture.gates.rejected = 0;
        fixture.selfTick(101);
        fixture.welcomeTick(101);
        check("关闭总开关不新增欢迎或自话", fixture.sent.isEmpty() && fixture.queue.size() == 1);
        List<Long> released = new ArrayList<>();
        fixture.queue.add(new Request(MAID, 0, 0, true, 9));
        fixture.queue.add(new Request(MAID, 0, 0, true, 9));
        fixture.queue.add(new Request(MAID, 0, 0, true, 10));
        Deque<Request> queue = fixture.queue;
        AutomaticDispatchRules.discardQueue(queue, Request::chain, id -> {
            check("释放链前队列已经清空", queue.isEmpty());
            released.add(id);
        });
        check("关闭清未派发队列且各链只释放一次", queue.isEmpty() && released.equals(List.of(9L, 10L)));
        fixture.gates.rejected = -1;
        AutomaticDispatchRules.drainReady(queue, () -> false, fixture.sent::add);
        check("重新开启不补发关闭前积压", fixture.sent.isEmpty());
        AutomaticDispatchRules.discardQueue(queue, Request::chain, released::add);
        check("重复清空无新增释放", released.size() == 2);

        fixture = new Fixture();
        fixture.selfTick(100);
        fixture.queue.add(new Request(MAID, 1, 1, false, 0));
        AutomaticDispatchRules.discardQueue(fixture.queue, Request::chain, released::add);
        check("队列清理不撤回已派发的一次", fixture.sent.size() == 1 && fixture.queue.isEmpty());
        fixture.runtime.acquireWelcome(100, 1);
        fixture.runtime.reset();
        check("停止后登录窗口不会带入新世界", fixture.runtime.loginTick(OWNER) == null);
        check("停止后低 tick 新世界欢迎额度恢复", fixture.runtime.acquireWelcome(0, 1));
        check("停止后低 tick 新世界自话额度恢复", fixture.runtime.acquireSelfTalk(0, () -> 100));
        check("停止后新的额度仍正常限流", !fixture.runtime.acquireSelfTalk(1, () -> {
            throw new AssertionError("拒绝时不应抽样");
        }));

        SelfTalkState.State stopped = SelfTalkState.get(-91003);
        stopped.deferredRequests.add(new SelfTalkState.DeferredRequest(SelfTalkState.RequestKind.SELF_TALK,
                null, null, null, 3, 10, 0, 0));
        stopped.welcomedPlayers.add(OWNER);
        int[] cancellations = {0};
        stopped.registerPlan(100, () -> cancellations[0]++, false);
        PlayerChatRequest playerRequest = new PlayerChatRequest(stopped.playerChats);
        playerRequest.dispatchReturned(100);
        SelfTalkRequestToken token = SelfTalkRequestToken.withGeneration(-91003, stopped.clearGeneration);
        SelfTalkState.dropAll();
        check("停服实际状态出口取消未完成规划", cancellations[0] == 1 && stopped.pendingPlans.isEmpty());
        check("停服实际状态出口退役请求与登记", !token.isValid() && stopped.playerChats.count() == 0);
        check("停服实际状态出口移除旧状态", SelfTalkState.peek(-91003) == null);
        SelfTalkState.State restarted = SelfTalkState.get(-91003);
        check("新世界状态不继承未派发队列或欢迎标记",
                restarted.deferredRequests.isEmpty() && restarted.welcomedPlayers.isEmpty());
        SelfTalkState.remove(-91003);
    }

    private static void interChatInitiation() {
        InterFixture inter = new InterFixture(new Fixture());
        inter.source.players = List.of();
        check("无附近玩家不发互聊", !inter.attempt(100) && inter.sent.isEmpty());
        check("无附近玩家不扫描候选、不消耗随机或额度", inter.candidateReads == 0
                && inter.candidateDraws == 0 && inter.source.randomDraws == 0 && inter.slotReads == 0);
        check("无附近玩家固定短退避", inter.nextTick == 140);
        inter = new InterFixture(new Fixture());
        inter.eligible = List.of();
        check("无合格搭档不发互聊", !inter.attempt(100) && inter.sent.isEmpty());
        check("无合格搭档不掷选人随机、不获取额度", inter.candidateReads == 1
                && inter.candidateDraws == 0 && inter.slotReads == 0 && inter.source.randomDraws == 0);
        check("无合格搭档固定短退避", inter.nextTick == 140);
        inter = new InterFixture(new Fixture());
        inter.source.pairLock = true;
        check("发起者对锁未过不发互聊", !inter.attempt(100) && inter.sent.isEmpty());
        check("发起者对锁在玩家和候选扫描前短路", inter.source.nearbyReads == 0
                && inter.candidateReads == 0 && inter.slotReads == 0 && inter.nextTick == 140);

        Fixture self = new Fixture();
        self.selfTick(100);
        inter = new InterFixture(self);
        check("自话占额度后互聊发起被限流", !inter.attempt(101) && inter.sent.isEmpty());
        check("互聊被限流前仍沿用一次候选随机", inter.candidateDraws == 1 && inter.slotReads == 1);
        check("互聊限流只加退避随机，不掷共享间隔及互聊冷却",
                self.randomDraws == 3 && inter.nextTick == 261);
        check("互聊退避不改自话冷却", self.nextTick == 500);
        check("额度到期互聊可以发起", inter.attempt(261) && inter.sent.size() == 1);
        check("发起请求保留双方归属", inter.sent.get(0).equals(new InterRequest(MAID, OTHER_OWNER)));
        check("互聊使用独立冷却并只抽一次间隔和冷却", inter.nextTick == 1161
                && self.nextTick == 500 && self.randomDraws == 5 && inter.candidateDraws == 2);

        self = new Fixture();
        inter = new InterFixture(self);
        check("互聊先取得共享发起额度", inter.attempt(100));
        self.selfTick(101);
        check("互聊占额度后自话不发不入队", self.sent.isEmpty() && self.queue.isEmpty());
        check("自话限流退避不改互聊冷却", self.nextTick == 261 && inter.nextTick == 1000
                && self.randomDraws == 3);
        check("互聊额度不影响欢迎额度", self.welcomeTick(101) && self.sent.size() == 1);

        List<UUID> candidates = List.of(MAID, OTHER_OWNER);
        check("候选随机下边界选择第一只", AutomaticDispatchRules.chooseResponder(candidates, () -> 0) == MAID);
        check("候选随机上边界附近选择最后一只",
                AutomaticDispatchRules.chooseResponder(candidates, () -> 0.999999) == OTHER_OWNER);
        int[] draws = {0};
        check("单个候选也消费一次随机", AutomaticDispatchRules.chooseResponder(List.of(MAID),
                () -> { draws[0]++; return 0.5; }) == MAID && draws[0] == 1);
        check("候选空时不消费随机", AutomaticDispatchRules.chooseResponder(List.of(), () -> {
            throw new AssertionError("没有候选不应随机");
        }) == null);
    }

    private record InterRequest(UUID initiator, UUID responder) {
    }

    /** 候选列表是实体扫描／资格过滤的输出快照，实际过滤仍由原有实体入口执行。 */
    private static final class InterFixture implements AutomaticDispatchRules.InterChatAttempt<UUID> {
        final Fixture source;
        final List<InterRequest> sent = new ArrayList<>();
        List<UUID> eligible = List.of(OTHER_OWNER);
        long tick;
        long nextTick;
        int candidateReads;
        int candidateDraws;
        int slotReads;

        InterFixture(Fixture source) { this.source = source; }
        boolean attempt(long tick) {
            this.tick = tick;
            return AutomaticDispatchRules.interChat(tick, 40, this, next -> nextTick = next);
        }
        @Override public boolean pairLocked() { return source.pairLocked(); }
        @Override public boolean playerNearby() { return source.playerNearby(false); }
        @Override public UUID responder() {
            candidateReads++;
            return AutomaticDispatchRules.chooseResponder(eligible, () -> { candidateDraws++; return 0; });
        }
        @Override public boolean acquireSlot() {
            slotReads++;
            return source.runtime.acquireSelfTalk(tick, () -> source.draw(100));
        }
        @Override public int retryTicks() { return source.draw(160); }
        @Override public void request(UUID responder) { sent.add(new InterRequest(source.maid, responder)); }
        @Override public int cooldownTicks() { return source.draw(900); }
    }

    private record PlayerInput(boolean alive, boolean spectator, boolean inRange) {
    }

    /** 仅记录请求参数；判断和队列转换全部由生产规则完成。 */
    private record Request(UUID maid, int keep, double range, boolean interChat, long chain) {
    }

    private static final class Gates implements AutomaticDispatchRules.Prerequisites {
        final List<String> reads = new ArrayList<>();
        int rejected = -1;
        boolean sleeping;
        boolean quiet = true;
        private boolean read(int index, String name) { reads.add(name); return rejected != index; }
        @Override public boolean enabled() { return read(0, "enabled"); }
        @Override public boolean managerAvailable() { return read(1, "manager"); }
        @Override public boolean aiEnabled() { return read(2, "ai"); }
        @Override public boolean siteAvailable() { return read(3, "site"); }
        @Override public boolean personaAvailable() { return read(4, "persona"); }
        @Override public boolean ownerPresent() { return read(5, "owner"); }
        @Override public boolean sleeping() { reads.add("sleeping"); return sleeping; }
        @Override public boolean sleepQuiet() { reads.add("quiet"); return quiet; }
    }

    private static final class Fixture implements AutomaticDispatchRules.SelfTalkAttempt,
            AutomaticDispatchRules.WelcomeAttempt, AutomaticDispatchRules.BusyFlags {
        final Gates gates = new Gates();
        final AutomaticDispatchRules.Runtime runtime;
        final AutomaticDispatchSettingsFixture settings = new AutomaticDispatchSettingsFixture();
        final SelfTalkState.State state = new SelfTalkState.State();
        final Deque<Request> queue = new ArrayDeque<>();
        final List<Request> sent = new ArrayList<>();
        Set<UUID> welcomed = new HashSet<>();
        List<PlayerInput> players = List.of(new PlayerInput(true, false, true));
        UUID maid = MAID;
        long nextTick;
        boolean online = true;
        boolean onlineEnabled = true;
        boolean offlineEnabled = true;
        boolean customization = true;
        boolean welcomeEnabled = true;
        boolean splitting;
        boolean pairLock;
        boolean lockOnSubmit;
        boolean triggerAccepted = true;
        boolean dropAtDispatch;
        int capacity = 2;
        int welcomeMaximum = 1;
        int randomDraws;
        int lockReads;
        int nearbyReads;
        int busyReads;
        int ownerReads;
        int triggerCalls;

        Fixture() { this(new AutomaticDispatchRules.Runtime()); }
        Fixture(AutomaticDispatchRules.Runtime runtime) {
            this.runtime = runtime;
            runtime.login(OWNER, 100);
        }
        void selfTick(long tick) {
            inWelcome = false;
            if (AutomaticDispatchRules.ready(gates)) {
                currentTick = tick;
                AutomaticDispatchRules.selfTalk(tick, nextTick, this, next -> nextTick = next);
            }
        }
        boolean welcomeTick(long tick) {
            inWelcome = true;
            if (!AutomaticDispatchRules.ready(gates)) return false;
            currentTick = tick;
            return AutomaticDispatchRules.welcome(runtime, welcomed, OWNER, tick, this, next -> nextTick = next);
        }
        private long currentTick;
        private int draw(int value) { randomDraws++; return value; }
        @Override public boolean pairLocked() { lockReads++; return pairLock || (lockOnSubmit && lockReads > 1); }
        @Override public boolean ownerOnline() { ownerReads++; return online; }
        @Override public boolean stateEnabled(boolean online) { return online ? onlineEnabled : offlineEnabled; }
        @Override public boolean playerEnabled() { return settings.enabled(customization, OWNER, maid); }
        @Override public boolean playerNearby(boolean online) {
            nearbyReads++;
            // inRange 是实体查询的输入快照；存活／旁观筛选用生产谓词。
            return players.stream().filter(PlayerInput::inRange)
                    .anyMatch(player -> AutomaticDispatchRules.nearbyPlayer(player.alive(), player::spectator));
        }
        @Override public boolean acquireSlot() {
            // 当前调用种类由规则入口显式指定，不能将欢迎额度接到共享额度。
            return inWelcome ? runtime.acquireWelcome(currentTick, welcomeMaximum)
                    : runtime.acquireSelfTalk(currentTick, () -> draw(100));
        }
        private boolean inWelcome;
        @Override public int retryTicks() { return draw(160); }
        @Override public void request(boolean online) {
            Request request = new Request(maid, online ? 3 : 7, online ? 10 : 30, false, 0);
            AutomaticDispatchRules.submitSelfTalk(queue, request, () -> state.interChatPending, Request::interChat,
                    this::pairLocked, () -> capacity, this::busy, value -> {
                        if (!dropAtDispatch) sent.add(value);
                    });
        }
        @Override public int cooldownTicks(boolean online) { return draw(online ? 400 : 800); }
        @Override public boolean busy() { busyReads++; return AutomaticDispatchRules.busy(this); }
        @Override public boolean sleeping() { return gates.sleeping; }
        @Override public boolean sleepQuiet() { return gates.quiet; }
        @Override public boolean splitting() { return splitting; }
        @Override public boolean selfTalkPending() { return state.selfTalkPending; }
        @Override public boolean interChatPending() { return state.interChatPending; }
        @Override public boolean playerChatPending() { return state.playerChats.count() > 0; }
        @Override public boolean planning() { return state.isPlanning(); }
        @Override public boolean enabled() { return welcomeEnabled; }
        @Override public int windowTicks() { return 200; }
        @Override public boolean trigger() {
            triggerCalls++;
            if (triggerAccepted) sent.add(new Request(maid, 3, 10, false, 0));
            return triggerAccepted;
        }
        @Override public int cooldownTicks() { return draw(400); }
    }
}
