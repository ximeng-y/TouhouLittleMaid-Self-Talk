package com.maidmod.selftalk.client;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.maidmod.selftalk.ServerSettingsService;
import com.maidmod.selftalk.mixin.MultiLineEditBoxAccessor;
import com.maidmod.selftalk.mixin.MultilineTextFieldAccessor;
import com.maidmod.selftalk.network.CustomPromptConfigRequestMessage;
import com.maidmod.selftalk.network.CustomPromptConfigResponseMessage;
import com.maidmod.selftalk.network.CustomPromptConfigSetMessage;
import com.maidmod.selftalk.network.EnvironmentContextConfigResponseMessage;
import com.maidmod.selftalk.network.InterChatConfigRequestMessage;
import com.maidmod.selftalk.network.InterChatConfigResponseMessage;
import com.maidmod.selftalk.network.InterChatConfigSetMessage;
import com.maidmod.selftalk.network.ReuseConfigResponseMessage;
import com.maidmod.selftalk.network.SelfTalkConfigRequestMessage;
import com.maidmod.selftalk.network.SelfTalkConfigResponseMessage;
import com.maidmod.selftalk.network.SelfTalkConfigSetMessage;
import com.maidmod.selftalk.network.SelfTalkPackets;
import com.maidmod.selftalk.network.ServerSettingsRequestMessage;
import com.maidmod.selftalk.network.ServerSettingsResponseMessage;
import com.maidmod.selftalk.network.SleepQuietConfigRequestMessage;
import com.maidmod.selftalk.network.SleepQuietConfigResponseMessage;
import com.maidmod.selftalk.network.SleepQuietConfigSetMessage;
import com.maidmod.selftalk.network.ToolConfigRequestMessage;
import com.maidmod.selftalk.network.ToolConfigResponseMessage;
import com.maidmod.selftalk.network.ToolConfigSetMessage;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.components.MultilineTextField;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.Whence;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * C 版女仆设置界面：玩家设置（4 类）与服务器设置（7 类）共用同一个原生 Screen。
 * <p>
 * 控件由本类与三个嵌入式面板管理，不使用整屏 {@code clearWidgets()}，避免清掉外部模组
 * 通过 {@code ScreenEvent.Init.Post} 添加的导航按钮。玩家页逐项保存；服务器页跨分类共用
 * {@link ServerSettingsPanel} 的草稿，一次提交全部改动。
 */
@OnlyIn(Dist.CLIENT)
public class SelfTalkPlayerSettingsScreen extends Screen {

    private static final int PROMPT_MAX_LENGTH = 2048;
    private static final int PROMPT_BOX_HEIGHT = 36;
    private static final int BUTTON_HEIGHT = 20;
    private static final int SCROLL_STEP = 32;
    private static final int OFFSCREEN = -10000;
    private static final int TIMEOUT_TICKS = 40;

    private static final String PREFIX = "config.maid_self_talk.screen.player_settings.";

    private enum Side { PLAYER, SERVER }

    private enum PlayerCategory {
        CHAT("chat", SetupUi.Icon.OPTIONS, ".category.chat", ".category.chat.tooltip"),
        PROMPTS("prompts", SetupUi.Icon.PROMPT, ".category.prompts", ".category.prompts.tooltip"),
        CONTEXT("context", SetupUi.Icon.BOOK, ".category.context", ".category.context.tooltip"),
        REUSE("reuse", SetupUi.Icon.CHEST, ".category.reuse", ".category.reuse.tooltip");

        final String key;
        final SetupUi.Icon icon;
        final String titleKey;
        final String tooltipKey;

        PlayerCategory(String key, SetupUi.Icon icon, String titleSuffix, String tooltipSuffix) {
            this.key = key;
            this.icon = icon;
            this.titleKey = PREFIX + titleSuffix.substring(1);
            this.tooltipKey = PREFIX + tooltipSuffix.substring(1);
        }
    }

    private enum LeaveTarget { CLOSE, PLAYER_TAB }

    private record Rect(int x, int y, int w, int h) {
        static final Rect EMPTY = new Rect(0, 0, 0, 0);

        boolean contains(double mx, double my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    private record Hint(SetupUi.Icon icon, String text, int color) {
    }

    private record NavItem(String key, String label, SetupUi.Icon icon, String tooltip, boolean selected,
                           Rect rect) {
    }

    /** 一组开关已发出未回包的查询条目；回包按序到达，逐条配对后决定本次回包能否覆盖本地状态 */
    private static final class SwitchQuery {
        final boolean refreshMaid;
        final long sentTick;
        boolean stale;

        SwitchQuery(boolean refreshMaid, long sentTick) {
            this.refreshMaid = refreshMaid;
            this.sentTick = sentTick;
        }
    }

    private final EntityMaid maid;
    private final Screen parent;
    private final EnvironmentContextPanel environmentContextPanel;
    private final SelfTalkReusePanel reusePanel;
    private final ServerSettingsPanel serverPanel;
    private final Component promptPlaceholder;
    private GuardedMultiLineEditBox globalPromptBox;
    private GuardedMultiLineEditBox maidPromptBox;

    // ===== 页面状态 =====
    private Side side = Side.PLAYER;
    private PlayerCategory playerCategory = PlayerCategory.CHAT;
    private String focusedKey;
    private boolean requestsSent;
    private boolean closing;
    private boolean cleanedUp;

    // ===== 五组玩家设置 =====
    private boolean selfLoaded;
    private boolean interLoaded;
    private boolean sleepLoaded;
    private boolean promptLoaded;
    private boolean toolLoaded;
    private boolean adminEnabled = true;
    private boolean globalEnabled = true;
    private boolean maidEnabled = true;
    private boolean interGlobalEnabled = true;
    private boolean interMaidEnabled = true;
    private boolean sleepGlobalEnabled = true;
    private boolean sleepMaidEnabled = true;
    private boolean toolFeatureEnabled = true;
    private boolean toolGlobalEnabled = false;
    private boolean toolMaidEnabled = false;
    private boolean promptAdminEnabled = true;
    private String globalPromptSynced = "";
    private String maidPromptSynced = "";
    private boolean dirtyPromptGlobal;
    private boolean dirtyPromptMaid;
    private boolean overrideEnabled;
    private boolean dirtyOverride;
    private boolean dirtySelf;
    private boolean dirtyInter;
    private boolean dirtySleep;
    private boolean dirtyTool;
    private boolean refreshSelfExpected;
    private boolean refreshInterExpected;
    private boolean refreshSleepExpected;
    private boolean refreshToolExpected;
    /** 超时清理发生在刷新途中后放宽本轮刷新：继续接受全局值匹配的回包并以最后到达为准，直到再次编辑或切换 */
    private boolean refreshSelfLenient;
    private boolean refreshInterLenient;
    private boolean refreshSleepLenient;
    private boolean refreshToolLenient;
    /** 本组发生过超时清理后残留迟到回包可能持续打乱队首配对，此后的刷新轮沿用放宽接受 */
    private boolean refreshSelfDesynced;
    private boolean refreshInterDesynced;
    private boolean refreshSleepDesynced;
    private boolean refreshToolDesynced;
    /** 各组已发出未回包的查询队列：回包按序与队首配对，避免已作废旧查询消耗新刷新预期 */
    private final ArrayDeque<SwitchQuery> selfQueries = new ArrayDeque<>();
    private final ArrayDeque<SwitchQuery> interQueries = new ArrayDeque<>();
    private final ArrayDeque<SwitchQuery> sleepQueries = new ArrayDeque<>();
    private final ArrayDeque<SwitchQuery> toolQueries = new ArrayDeque<>();
    /** 开关查询客户端 tick 计数，用于超时清理无回包的条目 */
    private long switchQueryTick;
    private boolean waitingBubblesEnabled = SelfTalkClientConfig.showAutonomousWaitingBubbles();
    private boolean suspendPromptListener;

    // ===== 首页服务器 ENABLED 查询（不建立服务器草稿） =====
    private UUID infoSessionId;
    private long infoSeq;
    private boolean infoActive;
    private int infoTicks;
    private boolean infoHasSnapshot;
    private boolean infoEnabledConfirmed;
    private int playerRetryTicks;

    // ===== 布局 =====
    private int frameX;
    private int frameY;
    private int frameW;
    private int frameH;
    private int headerX;
    private int headerY;
    private int headerW;
    private int headerH;
    private int footerX;
    private int footerY;
    private int footerW;
    private int footerH;
    private int mainX;
    private int mainY;
    private int mainW;
    private int mainH;
    private boolean narrow;
    private int navX;
    private int navY;
    private int navW;
    private int navH;
    private int navTitleH;
    private int navScroll;
    /** 当前布局下分类导航可滚动的最大偏移（正数，实际偏移取负） */
    private int navMaxScroll;
    /** 仅在切换分类、外部切换或缩放后按需把选中项滚入视野，避免抵消手动滚动 */
    private boolean navEnsurePending;
    private int viewX;
    private int viewY;
    private int viewW;
    private int viewH;
    private int viewPadX;
    private int titleY;
    private int titleHeight;
    private int titleBorderY;
    private boolean subtitleInline;
    private List<String> titleLines = List.of();
    private List<String> subtitleLines = List.of();
    private int bodyX;
    private int bodyY;
    private int bodyW;
    private int bodyH;
    private Rect bodyRect = Rect.EMPTY;
    private Rect tabPlayerRect = Rect.EMPTY;
    private Rect tabServerRect = Rect.EMPTY;
    private Rect closeRect = Rect.EMPTY;
    private Rect brandMaidRect = Rect.EMPTY;
    private String brandMaidFull = "";
    private boolean brandMaidTruncated;
    private List<NavItem> navItems = List.of();
    private Hint footerHint;
    private List<String> footerLines = List.of();
    private Rect footerCompleteRect = Rect.EMPTY;
    private Rect footerUndoRect = Rect.EMPTY;
    private Rect footerApplyRect = Rect.EMPTY;

    // ===== 聊天设置布局 =====
    private Rect chatBody = Rect.EMPTY;
    private Rect chatHeaderLabelRect = Rect.EMPTY;
    private Rect chatHeaderGlobalRect = Rect.EMPTY;
    private Rect chatHeaderMaidRect = Rect.EMPTY;
    private final Rect[] chatLabelRects = new Rect[4];
    private final Rect[] chatGlobalRects = new Rect[4];
    private final Rect[] chatSingleRects = new Rect[4];
    private Rect chatLocalTitleRect = Rect.EMPTY;
    private Rect chatBubbleLabelRect = Rect.EMPTY;
    private Rect chatBubbleRect = Rect.EMPTY;
    private Rect chatNoteRect = Rect.EMPTY;
    private Rect chatScrollTrack = Rect.EMPTY;
    private Rect chatScrollThumb = Rect.EMPTY;
    private int chatScroll;
    private int chatMaxScroll;
    private int chatRowW;

    // ===== Prompt 布局 =====
    private Rect promptGlobalCaptionRect = Rect.EMPTY;
    private Rect promptGlobalBoxRect = Rect.EMPTY;
    private Rect promptMaidCaptionRect = Rect.EMPTY;
    private Rect promptMaidBoxRect = Rect.EMPTY;
    private Rect promptOverrideRect = Rect.EMPTY;
    private Rect promptHintRect = Rect.EMPTY;
    private Rect promptScrollTrack = Rect.EMPTY;
    private Rect promptScrollThumb = Rect.EMPTY;
    private int promptScroll;
    private int promptMaxScroll;

    // ===== 滚动条拖动 =====
    private int scrollDragKind; // 0 无，1 聊天设置，2 Prompt
    private int scrollDragGrab;
    /** 当前由哪只 Prompt 输入框接收本次左键按下（含正文选字与内滚动条） */
    private GuardedMultiLineEditBox promptDragBox;

    // ===== 服务器离开确认框 =====
    private boolean dialogOpen;
    private boolean dialogExternal;
    private boolean dialogInvalid;
    private LeaveTarget dialogTarget;
    private String dialogReturnFocus;
    private String dialogFocus = "dialog.cancel";
    private Rect dialogRect = Rect.EMPTY;
    private Rect dialogCloseRect = Rect.EMPTY;
    private Rect dialogCancelRect = Rect.EMPTY;
    private Rect dialogDiscardRect = Rect.EMPTY;
    private Rect dialogYesRect = Rect.EMPTY;
    private List<String> dialogMessageLines = List.of();
    private boolean externalMouseDown;

    public SelfTalkPlayerSettingsScreen(EntityMaid maid) {
        this(maid, null);
    }

    public SelfTalkPlayerSettingsScreen(EntityMaid maid, Screen parent) {
        super(Component.translatable(PREFIX + "title"));
        this.maid = maid;
        this.parent = parent;
        Font font = Minecraft.getInstance().font;
        this.environmentContextPanel = new EnvironmentContextPanel(font);
        this.reusePanel = new SelfTalkReusePanel(font);
        this.reusePanel.setMaidNameSupplier(() -> this.maid == null ? "" : this.maid.getName().getString());
        this.reusePanel.setHistoryConfirmedFullSupplier(() -> this.environmentContextPanel.isHistoryConfirmedFull());
        this.serverPanel = new ServerSettingsPanel(font);
        this.promptPlaceholder = Component.translatable(PREFIX + "custom_prompt.placeholder");
        this.globalPromptBox = createPromptBox(true, font, 160);
        this.maidPromptBox = createPromptBox(false, font, 160);
    }

    /** 创建一只按指定外宽换行的 Prompt 输入框；显式传入字体，避免构造期 Screen.font 尚未赋值 */
    private GuardedMultiLineEditBox createPromptBox(boolean global, Font font, int width) {
        GuardedMultiLineEditBox box = new GuardedMultiLineEditBox(
                font, 0, -2000, width, PROMPT_BOX_HEIGHT, promptPlaceholder);
        box.setCharacterLimit(PROMPT_MAX_LENGTH);
        box.setValueListener(value -> {
            if (!suspendPromptListener) {
                if (global) {
                    dirtyPromptGlobal = true;
                } else {
                    dirtyPromptMaid = true;
                }
            }
        });
        return box;
    }

    @Override
    protected void init() {
        // 不在 init/resize 重建本页控件：保留当前页签、草稿、滚动和外部导航按钮。
        if (!requestsSent) {
            requestsSent = true;
            sendAllPlayerRequests();
            startInfoQuery();
        }
    }

    @Override
    public void resize(Minecraft minecraft, int width, int height) {
        // 不调用 super.resize，避免重建控件与清空输入框；布局在下次 updateLayout 按新尺寸重算。
        this.width = width;
        this.height = height;
        this.font = minecraft.font;
        this.scrollDragKind = 0;
        this.externalMouseDown = false;
        endPromptDrag();
        ensureNavSelectedVisible();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // ===== 网络与状态 =====

    private boolean connected() {
        return Minecraft.getInstance().getConnection() != null;
    }

    private String maidName() {
        return maid == null ? "" : maid.getName().getString();
    }

    private void sendAllPlayerRequests() {
        if (!connected()) {
            return;
        }
        UUID maidUuid = maid == null ? null : maid.getUUID();
        if (maidUuid == null) {
            return;
        }
        sendSelfRequest(false);
        sendInterRequest(false);
        sendSleepRequest(false);
        SelfTalkPackets.CHANNEL.sendToServer(new CustomPromptConfigRequestMessage(maidUuid));
        sendToolRequest(false);
    }

    private void sendMissingPlayerRequests() {
        if (!connected()) {
            return;
        }
        UUID maidUuid = maid == null ? null : maid.getUUID();
        if (maidUuid == null) {
            return;
        }
        if (!selfLoaded) {
            sendSelfRequest(false);
        }
        if (!interLoaded) {
            sendInterRequest(false);
        }
        if (!sleepLoaded) {
            sendSleepRequest(false);
        }
        if (!promptLoaded) {
            SelfTalkPackets.CHANNEL.sendToServer(new CustomPromptConfigRequestMessage(maidUuid));
        }
        if (!toolLoaded) {
            sendToolRequest(false);
        }
    }

    private void sendSelfRequest(boolean refreshMaid) {
        if (maid == null || !connected()) {
            return;
        }
        selfQueries.add(new SwitchQuery(refreshMaid, switchQueryTick));
        SelfTalkPackets.CHANNEL.sendToServer(new SelfTalkConfigRequestMessage(maid.getUUID()));
    }

    private void sendInterRequest(boolean refreshMaid) {
        if (maid == null || !connected()) {
            return;
        }
        interQueries.add(new SwitchQuery(refreshMaid, switchQueryTick));
        SelfTalkPackets.CHANNEL.sendToServer(new InterChatConfigRequestMessage(maid.getUUID()));
    }

    private void sendSleepRequest(boolean refreshMaid) {
        if (maid == null || !connected()) {
            return;
        }
        sleepQueries.add(new SwitchQuery(refreshMaid, switchQueryTick));
        SelfTalkPackets.CHANNEL.sendToServer(new SleepQuietConfigRequestMessage(maid.getUUID()));
    }

    private void sendToolRequest(boolean refreshMaid) {
        if (maid == null || !connected()) {
            return;
        }
        toolQueries.add(new SwitchQuery(refreshMaid, switchQueryTick));
        SelfTalkPackets.CHANNEL.sendToServer(new ToolConfigRequestMessage(maid.getUUID()));
    }

    /** 单只编辑或再次切换全局前，把本组在途的刷新查询标为作废，其回包只出队不覆盖状态 */
    private static void invalidatePendingRefreshes(ArrayDeque<SwitchQuery> queries) {
        for (SwitchQuery query : queries) {
            if (query.refreshMaid) {
                query.stale = true;
            }
        }
    }

    /** 重查五组前作废全部在途查询，迟到旧回包不覆盖重查后的状态 */
    private static void invalidateAllPendingQueries(ArrayDeque<SwitchQuery> queries) {
        for (SwitchQuery query : queries) {
            query.stale = true;
        }
    }

    /** 清理队首超过 TIMEOUT_TICKS 仍未回包的条目：被限流丢弃的查询没有回包，避免死条目持续占队首 */
    private boolean pruneExpiredSwitchQueries(ArrayDeque<SwitchQuery> queries) {
        boolean pruned = false;
        while (!queries.isEmpty() && switchQueryTick - queries.peek().sentTick >= TIMEOUT_TICKS) {
            queries.poll();
            pruned = true;
        }
        return pruned;
    }

    /**
     * 在途查询超时后的失效恢复：未加载组只清死条目，由原 playerRetryTicks 缺失重试补查；
     * 已加载组超时后按组只补查一次（仍需刷新补刷新查询，本地干净补基础查询），不清 dirty 以保留后续单只编辑保护。
     */
    private void tickSwitchQueryTimeouts() {
        switchQueryTick++;
        if (pruneExpiredSwitchQueries(selfQueries)) {
            refreshSelfDesynced = true;
            if (selfLoaded) {
                if (refreshSelfExpected) {
                    refreshSelfLenient = true;
                    sendSelfRequest(true);
                } else if (!dirtySelf) {
                    sendSelfRequest(false);
                }
            }
        }
        if (pruneExpiredSwitchQueries(interQueries)) {
            refreshInterDesynced = true;
            if (interLoaded) {
                if (refreshInterExpected) {
                    refreshInterLenient = true;
                    sendInterRequest(true);
                } else if (!dirtyInter) {
                    sendInterRequest(false);
                }
            }
        }
        if (pruneExpiredSwitchQueries(sleepQueries)) {
            refreshSleepDesynced = true;
            if (sleepLoaded) {
                if (refreshSleepExpected) {
                    refreshSleepLenient = true;
                    sendSleepRequest(true);
                } else if (!dirtySleep) {
                    sendSleepRequest(false);
                }
            }
        }
        if (pruneExpiredSwitchQueries(toolQueries)) {
            refreshToolDesynced = true;
            if (toolLoaded) {
                if (refreshToolExpected) {
                    refreshToolLenient = true;
                    sendToolRequest(true);
                } else if (!dirtyTool) {
                    sendToolRequest(false);
                }
            }
        }
    }

    /**
     * 同组查询回包按发出顺序到达，优先与队首在途查询配对后决定是否接受本次回包。
     * 已作废查询的回包不消耗新查询的刷新预期；无回包的死条目由 tickSwitchQueryTimeouts 超时清出，队列为空时退回原 dirty/预期守卫。
     * 超时放宽本轮刷新后，不再依赖队首配对，继续接受全局值匹配的快照并以最后到达的为准。
     */
    private static boolean acceptSwitchResponse(ArrayDeque<SwitchQuery> queries, boolean dirty, boolean refreshExpected,
                                                boolean lenient, boolean localGlobal, boolean responseGlobal) {
        if (lenient) {
            if (!queries.isEmpty()) {
                queries.poll();
            }
            return refreshExpected && localGlobal == responseGlobal;
        }
        if (!queries.isEmpty()) {
            SwitchQuery query = queries.poll();
            if (query.stale) {
                return false;
            }
            if (query.refreshMaid) {
                return refreshExpected && localGlobal == responseGlobal;
            }
            return !dirty;
        }
        return !dirty || (refreshExpected && localGlobal == responseGlobal);
    }

    private void startInfoQuery() {
        if (!connected()) {
            return;
        }
        infoSessionId = UUID.randomUUID();
        infoSeq = 1;
        infoActive = true;
        infoTicks = 0;
        infoHasSnapshot = false;
        infoEnabledConfirmed = false;
        SelfTalkPackets.CHANNEL.sendToServer(new ServerSettingsRequestMessage(infoSessionId, infoSeq));
    }

    private void handleInfoSnapshot(ServerSettingsResponseMessage msg) {
        infoHasSnapshot = true;
        infoEnabledConfirmed = Boolean.TRUE.equals(msg.getValue(0));
        infoActive = false;
    }

    /** 回到玩家页重查五组，释放旧守卫并作废重查前的刷新预期 */
    private void requeryPlayerSettings() {
        if (!connected() || maid == null) {
            return;
        }
        flushPromptEdits();
        if (globalPromptBox.getValue().equals(globalPromptSynced)) {
            dirtyPromptGlobal = false;
        }
        if (maidPromptBox.getValue().equals(maidPromptSynced)) {
            dirtyPromptMaid = false;
        }
        dirtyOverride = false;
        // 玩家开关没有回包确认；回到玩家页重查时清掉旧守卫，让新快照纠正被拒的本地值。
        // 重查后若再做新编辑会重新置脏；旧刷新预期也清掉，迟到的旧响应不能覆盖新编辑。
        dirtySelf = false;
        dirtyInter = false;
        dirtySleep = false;
        dirtyTool = false;
        refreshSelfExpected = false;
        refreshInterExpected = false;
        refreshSleepExpected = false;
        refreshToolExpected = false;
        refreshSelfLenient = false;
        refreshInterLenient = false;
        refreshSleepLenient = false;
        refreshToolLenient = false;
        invalidateAllPendingQueries(selfQueries);
        invalidateAllPendingQueries(interQueries);
        invalidateAllPendingQueries(sleepQueries);
        invalidateAllPendingQueries(toolQueries);
        sendAllPlayerRequests();
        playerRetryTicks = 0;
    }

    // ===== 旧五组回包入口（由客户端辅助转发） =====

    public void applyResponse(boolean adminEnabled, boolean globalEnabled, boolean maidEnabled) {
        this.adminEnabled = adminEnabled;
        boolean accept = acceptSwitchResponse(selfQueries, dirtySelf, refreshSelfExpected, refreshSelfLenient,
                this.globalEnabled, globalEnabled);
        if (accept) {
            this.globalEnabled = globalEnabled;
            this.maidEnabled = maidEnabled;
            if (!refreshSelfLenient) {
                refreshSelfExpected = false;
            }
        }
        selfLoaded = true;
    }

    public void applyInterChatResponse(boolean adminEnabled, boolean globalEnabled, boolean maidEnabled) {
        this.adminEnabled = adminEnabled;
        boolean accept = acceptSwitchResponse(interQueries, dirtyInter, refreshInterExpected, refreshInterLenient,
                this.interGlobalEnabled, globalEnabled);
        if (accept) {
            this.interGlobalEnabled = globalEnabled;
            this.interMaidEnabled = maidEnabled;
            if (!refreshInterLenient) {
                refreshInterExpected = false;
            }
        }
        interLoaded = true;
    }

    public void applySleepQuietResponse(boolean globalEnabled, boolean maidEnabled) {
        boolean accept = acceptSwitchResponse(sleepQueries, dirtySleep, refreshSleepExpected, refreshSleepLenient,
                this.sleepGlobalEnabled, globalEnabled);
        if (accept) {
            this.sleepGlobalEnabled = globalEnabled;
            this.sleepMaidEnabled = maidEnabled;
            if (!refreshSleepLenient) {
                refreshSleepExpected = false;
            }
        }
        sleepLoaded = true;
    }

    public void applyCustomPromptResponse(boolean adminEnabled, String globalPrompt,
                                          String maidPrompt, boolean overrideEnabled) {
        this.promptAdminEnabled = adminEnabled;
        this.adminEnabled = adminEnabled;
        if (!dirtyPromptGlobal) {
            this.globalPromptSynced = globalPrompt == null ? "" : globalPrompt;
            if (globalPromptBox != null) {
                suspendPromptListener = true;
                globalPromptBox.setValue(this.globalPromptSynced);
                suspendPromptListener = false;
            }
        }
        if (!dirtyPromptMaid) {
            this.maidPromptSynced = maidPrompt == null ? "" : maidPrompt;
            if (maidPromptBox != null) {
                suspendPromptListener = true;
                maidPromptBox.setValue(this.maidPromptSynced);
                suspendPromptListener = false;
            }
        }
        if (!dirtyOverride) {
            this.overrideEnabled = overrideEnabled;
        }
        promptLoaded = true;
        syncPromptBoxFocus();
    }

    public void applyToolResponse(boolean toolAdminEnabled, boolean globalEnabled, boolean maidEnabled) {
        this.toolFeatureEnabled = toolAdminEnabled;
        boolean accept = acceptSwitchResponse(toolQueries, dirtyTool, refreshToolExpected, refreshToolLenient,
                this.toolGlobalEnabled, globalEnabled);
        if (accept) {
            this.toolGlobalEnabled = globalEnabled;
            this.toolMaidEnabled = maidEnabled;
            if (!refreshToolLenient) {
                refreshToolExpected = false;
            }
        }
        toolLoaded = true;
    }

    public void applyEnvironmentContextResponse(EnvironmentContextConfigResponseMessage msg) {
        environmentContextPanel.applyResponse(msg);
    }

    public void applyReuseConfigResponse(ReuseConfigResponseMessage msg) {
        reusePanel.applyResponse(msg);
    }

    public void applyServerSettingsResponse(ServerSettingsResponseMessage msg) {
        if (msg == null || !msg.isValid()) {
            return;
        }
        if (infoActive && infoSessionId != null && infoSessionId.equals(msg.getSessionId())) {
            if (msg.getSeq() == infoSeq) {
                if (msg.getResult() == ServerSettingsService.RESULT_OK_QUERY) {
                    handleInfoSnapshot(msg);
                } else {
                    infoActive = false;
                }
            }
            return;
        }
        if (serverPanel.isOpen()) {
            if (serverPanel.isCurrentResponse(msg)) {
                // 服务器页任何已接受的回包都带来权威 ENABLED
                handleInfoSnapshot(msg);
            }
            serverPanel.applyResponse(msg);
        }
    }

    // ===== 五组玩家操作 =====

    private boolean selfEditable() {
        return selfLoaded && adminEnabled && connected();
    }

    private boolean interEditable() {
        return interLoaded && adminEnabled && connected();
    }

    private boolean sleepEditable() {
        return sleepLoaded && connected();
    }

    private boolean toolEditable() {
        return toolLoaded && adminEnabled && toolFeatureEnabled && connected();
    }

    private boolean promptEditable() {
        return promptLoaded && promptAdminEnabled && connected();
    }

    private void toggleSelfGlobal() {
        if (!selfEditable()) {
            return;
        }
        boolean next = !globalEnabled;
        SelfTalkPackets.CHANNEL.sendToServer(new SelfTalkConfigSetMessage(Optional.empty(), next));
        globalEnabled = next;
        dirtySelf = true;
        refreshSelfExpected = false;
        refreshSelfLenient = false;
        invalidatePendingRefreshes(selfQueries);
        if (!next) {
            maidEnabled = false;
        } else if (connected() && maid != null) {
            sendSelfRequest(true);
            refreshSelfExpected = true;
            refreshSelfLenient = refreshSelfDesynced;
        }
    }

    private void toggleSelfMaid() {
        if (!selfEditable() || !globalEnabled || maid == null) {
            return;
        }
        boolean next = !maidEnabled;
        SelfTalkPackets.CHANNEL.sendToServer(
                new SelfTalkConfigSetMessage(Optional.of(maid.getUUID()), next));
        maidEnabled = next;
        dirtySelf = true;
        refreshSelfExpected = false;
        refreshSelfLenient = false;
        invalidatePendingRefreshes(selfQueries);
    }

    private void toggleInterGlobal() {
        if (!interEditable()) {
            return;
        }
        boolean next = !interGlobalEnabled;
        SelfTalkPackets.CHANNEL.sendToServer(new InterChatConfigSetMessage(Optional.empty(), next));
        interGlobalEnabled = next;
        dirtyInter = true;
        refreshInterExpected = false;
        refreshInterLenient = false;
        invalidatePendingRefreshes(interQueries);
        if (!next) {
            interMaidEnabled = false;
        } else if (connected() && maid != null) {
            sendInterRequest(true);
            refreshInterExpected = true;
            refreshInterLenient = refreshInterDesynced;
        }
    }

    private void toggleInterMaid() {
        if (!interEditable() || !interGlobalEnabled || maid == null) {
            return;
        }
        boolean next = !interMaidEnabled;
        SelfTalkPackets.CHANNEL.sendToServer(
                new InterChatConfigSetMessage(Optional.of(maid.getUUID()), next));
        interMaidEnabled = next;
        dirtyInter = true;
        refreshInterExpected = false;
        refreshInterLenient = false;
        invalidatePendingRefreshes(interQueries);
    }

    private void toggleSleepGlobal() {
        if (!sleepEditable()) {
            return;
        }
        boolean next = !sleepGlobalEnabled;
        SelfTalkPackets.CHANNEL.sendToServer(new SleepQuietConfigSetMessage(Optional.empty(), next));
        sleepGlobalEnabled = next;
        dirtySleep = true;
        refreshSleepExpected = false;
        refreshSleepLenient = false;
        invalidatePendingRefreshes(sleepQueries);
        if (next) {
            sleepMaidEnabled = true;
        } else if (connected() && maid != null) {
            sendSleepRequest(true);
            refreshSleepExpected = true;
            refreshSleepLenient = refreshSleepDesynced;
        }
    }

    private void toggleSleepMaid() {
        if (!sleepEditable() || sleepGlobalEnabled || maid == null) {
            return;
        }
        boolean next = !sleepMaidEnabled;
        SelfTalkPackets.CHANNEL.sendToServer(
                new SleepQuietConfigSetMessage(Optional.of(maid.getUUID()), next));
        sleepMaidEnabled = next;
        dirtySleep = true;
        refreshSleepExpected = false;
        refreshSleepLenient = false;
        invalidatePendingRefreshes(sleepQueries);
    }

    private void toggleToolGlobal() {
        if (!toolEditable()) {
            return;
        }
        boolean next = !toolGlobalEnabled;
        SelfTalkPackets.CHANNEL.sendToServer(new ToolConfigSetMessage(Optional.empty(), next));
        toolGlobalEnabled = next;
        dirtyTool = true;
        refreshToolExpected = false;
        refreshToolLenient = false;
        invalidatePendingRefreshes(toolQueries);
        if (next) {
            if (connected() && maid != null) {
                sendToolRequest(true);
                refreshToolExpected = true;
                refreshToolLenient = refreshToolDesynced;
            }
        } else {
            toolMaidEnabled = false;
        }
    }

    private void toggleToolMaid() {
        if (!toolEditable() || !toolGlobalEnabled || maid == null) {
            return;
        }
        boolean next = !toolMaidEnabled;
        SelfTalkPackets.CHANNEL.sendToServer(new ToolConfigSetMessage(Optional.of(maid.getUUID()), next));
        toolMaidEnabled = next;
        dirtyTool = true;
        refreshToolExpected = false;
        refreshToolLenient = false;
        invalidatePendingRefreshes(toolQueries);
    }

    private void toggleWaitingBubbles() {
        boolean next = !waitingBubblesEnabled;
        SelfTalkClientConfig.setShowAutonomousWaitingBubbles(next);
        waitingBubblesEnabled = next;
    }

    private void toggleOverride() {
        if (!promptEditable()) {
            return;
        }
        boolean next = !overrideEnabled;
        SelfTalkPackets.CHANNEL.sendToServer(
                new CustomPromptConfigSetMessage(Optional.empty(), Optional.empty(), Optional.of(next)));
        overrideEnabled = next;
        dirtyOverride = true;
    }

    /** 纯空白按空串清除，其他输入保留原文与换行；只发送变化段 */
    private void flushPromptEdits() {
        if (!promptLoaded || !promptAdminEnabled || !connected()) {
            return;
        }
        flushOnePrompt(globalPromptBox, true);
        flushOnePrompt(maidPromptBox, false);
    }

    private void flushOnePrompt(MultiLineEditBox box, boolean global) {
        if (box == null) {
            return;
        }
        String raw = box.getValue();
        String cleaned = raw == null ? "" : raw;
        if (!cleaned.isEmpty() && cleaned.trim().isEmpty()) {
            cleaned = "";
        }
        if (!cleaned.equals(raw)) {
            suspendPromptListener = true;
            box.setValue(cleaned);
            suspendPromptListener = false;
        }
        String synced = global ? globalPromptSynced : maidPromptSynced;
        if (cleaned.equals(synced)) {
            return;
        }
        if (global) {
            SelfTalkPackets.CHANNEL.sendToServer(
                    new CustomPromptConfigSetMessage(Optional.empty(), Optional.of(cleaned), Optional.empty()));
            globalPromptSynced = cleaned;
        } else if (maid != null) {
            SelfTalkPackets.CHANNEL.sendToServer(
                    new CustomPromptConfigSetMessage(Optional.of(maid.getUUID()), Optional.of(cleaned), Optional.empty()));
            maidPromptSynced = cleaned;
        }
    }

    // ===== tick =====

    @Override
    public void tick() {
        super.tick();
        globalPromptBox.tick();
        maidPromptBox.tick();
        environmentContextPanel.tick();
        reusePanel.tick();
        serverPanel.tick();

        if (infoActive) {
            if (!connected()) {
                infoActive = false;
            } else {
                infoTicks++;
                if (infoTicks >= TIMEOUT_TICKS) {
                    infoTicks = 0;
                    if (infoSessionId != null) {
                        SelfTalkPackets.CHANNEL.sendToServer(
                                new ServerSettingsRequestMessage(infoSessionId, infoSeq));
                    }
                }
            }
        }

        tickSwitchQueryTimeouts();

        playerRetryTicks++;
        if (playerRetryTicks >= TIMEOUT_TICKS) {
            playerRetryTicks = 0;
            if (!selfLoaded || !interLoaded || !sleepLoaded || !promptLoaded || !toolLoaded) {
                sendMissingPlayerRequests();
            }
        }
    }

    @Override
    public void removed() {
        if (!cleanedUp) {
            cleanupForRemoval();
        }
        super.removed();
    }

    // ===== 布局 =====

    private void updateLayout() {
        int width = this.width;
        int height = this.height;

        // 1. 外框：标准参考约 460×312 GUI 像素，预留左上角外部导航按钮区域
        int reserveLeft = width >= 360 ? 50 : 4;
        int reserveTop = height >= 260 ? 26 : 4;
        int maxW = Math.max(200, Math.min(460, width - 12));
        int maxH = Math.max(150, Math.min(312, height - 12));
        int fx = Math.max(reserveLeft, (width - maxW) / 2);
        int fy = Math.max(reserveTop, (height - maxH) / 2);
        int fw = maxW;
        int fh = maxH;
        if (fx + fw > width - 4) {
            fw = Math.max(160, width - 4 - fx);
        }
        if (fy + fh > height - 4) {
            fh = Math.max(120, height - 4 - fy);
        }
        frameX = fx;
        frameY = fy;
        frameW = fw;
        frameH = fh;
        headerX = frameX + 5;
        headerY = frameY + 5;
        headerW = Math.max(40, frameW - 10);
        headerH = 36;
        mainX = headerX;
        mainY = headerY + headerH;
        mainW = headerW;
        int footerWW = headerW;

        // 2. 先计算底栏按钮与状态文本（底栏高度由文本换行决定）
        footerHint = side == Side.PLAYER ? playerHint() : null;
        String statusText;
        int statusColor;
        SetupUi.Icon statusIcon = null;
        if (side == Side.SERVER) {
            ServerSettingsPanel.Status status = serverPanel.status();
            statusText = status.text().getString();
            statusColor = status.color();
        } else {
            statusText = footerHint.text();
            statusColor = footerHint.color();
            statusIcon = footerHint.icon();
        }
        int btnH = BUTTON_HEIGHT;
        int gap = 4;
        int padding = 8;
        Rect complete = Rect.EMPTY;
        Rect undo = Rect.EMPTY;
        Rect apply = Rect.EMPTY;
        int buttonsLeft = frameX + frameW - 5 - padding;
        if (side == Side.PLAYER) {
            int w = Math.max(54, font.width(Component.translatable(PREFIX + "done").getString()) + 18);
            buttonsLeft -= w;
            complete = new Rect(buttonsLeft, 0, w, btnH);
            buttonsLeft -= gap;
        } else {
            int applyW = Math.max(54, font.width(Component.translatable(PREFIX + "footer.apply").getString()) + 18);
            int undoW = Math.max(58, font.width(Component.translatable(PREFIX + "footer.undo").getString()) + 18);
            buttonsLeft -= applyW;
            apply = new Rect(buttonsLeft, 0, applyW, btnH);
            buttonsLeft -= gap;
            buttonsLeft -= undoW;
            undo = new Rect(buttonsLeft, 0, undoW, btnH);
        }
        int textLeft = frameX + 5 + padding + (statusIcon == null ? 0 : 10);
        int textMaxW = Math.max(50, buttonsLeft - 6 - textLeft);
        footerLines = SetupUi.wrapText(font, statusText == null ? "" : statusText, textMaxW);
        int fh2 = Math.max(28, footerLines.size() * font.lineHeight + 12);
        fh2 = Math.min(fh2, Math.max(28, frameH / 3));
        footerH = fh2;
        footerX = frameX + 5;
        footerW = footerWW;
        footerY = frameY + frameH - 5 - footerH;
        int btnY = footerY + (footerH - btnH) / 2;
        footerCompleteRect = complete.equals(Rect.EMPTY) ? Rect.EMPTY : new Rect(complete.x, btnY, complete.w, btnH);
        footerUndoRect = undo.equals(Rect.EMPTY) ? Rect.EMPTY : new Rect(undo.x, btnY, undo.w, btnH);
        footerApplyRect = apply.equals(Rect.EMPTY) ? Rect.EMPTY : new Rect(apply.x, btnY, apply.w, btnH);
        footerStatusX = textLeft;
        footerStatusY = footerY + (footerH - footerLines.size() * font.lineHeight) / 2;
        footerStatusColor = statusColor;
        footerStatusIcon = statusIcon;
        footerStatusMaxW = textMaxW;
        footerStatusText = statusText == null ? "" : statusText;

        // 3. 主体区域
        if (mainY >= footerY - 8) {
            footerY = Math.min(footerY, mainY + 8);
        }
        mainH = Math.max(30, footerY - mainY);

        narrow = frameW < 330;
        if (narrow) {
            navX = mainX;
            navY = mainY;
            navW = mainW;
            navH = 24;
            navTitleH = 0;
            viewX = mainX;
            viewY = mainY + navH;
            viewW = mainW;
            viewH = Math.max(20, mainH - navH);
            navScroll = clampNavScroll(navScroll);
        } else {
            int sidebarW = Math.max(76, Math.min(112, (int) Math.round(mainW * 0.23)));
            navX = mainX;
            navY = mainY;
            navW = sidebarW;
            navH = mainH;
            navTitleH = 14;
            viewX = mainX + sidebarW;
            viewY = mainY;
            viewW = mainW - sidebarW;
            viewH = mainH;
            navScroll = clampNavScroll(navScroll);
        }

        // 4. 页签与关闭按钮（头部右侧）
        Component tabPlayerLabel = Component.translatable(PREFIX + "tab.player");
        Component tabServerLabel = Component.translatable(PREFIX + "tab.server");
        int tabH = 22;
        int closeSize = 20;
        int closeX = headerX + headerW - 8 - closeSize;
        closeRect = new Rect(closeX, headerY + (headerH - closeSize) / 2, closeSize, closeSize);
        int tabRight = closeX - 4;
        int iconW = 8;
        int tabTextPlayerW = font.width(tabPlayerLabel.getString());
        int tabTextServerW = font.width(tabServerLabel.getString());
        int tabPlayerW = Math.max(50, iconW + 4 + tabTextPlayerW + 14);
        int tabServerW = Math.max(50, iconW + 4 + tabTextServerW + 14);
        int availableTabs = tabRight - (headerX + 8 + 60);
        if (tabPlayerW + tabServerW + 3 > availableTabs && availableTabs > 30) {
            int each = Math.max(28, (availableTabs - 3) / 2);
            tabPlayerW = each;
            tabServerW = each;
        }
        int tabY = headerY + (headerH - tabH) / 2;
        tabServerRect = new Rect(tabRight - tabServerW, tabY, tabServerW, tabH);
        tabPlayerRect = new Rect(tabServerRect.x - 3 - tabPlayerW, tabY, tabPlayerW, tabH);
        String maidNameStr = maidName();
        int brandTextX = headerX + 8 + 16 + 6;
        int brandMaxW = Math.max(20, tabPlayerRect.x - 6 - brandTextX);
        String shownMaid = SetupUi.ellipsize(font, maidNameStr, brandMaxW);
        brandMaidFull = maidNameStr;
        brandMaidTruncated = !shownMaid.equals(maidNameStr);
        int brandTitleY = headerY + (headerH - 20) / 2;
        brandMaidRect = new Rect(brandTextX, brandTitleY + 11, Math.min(font.width(shownMaid), brandMaxW), font.lineHeight);
        brandMaidShown = shownMaid;

        // 5. 导航分类
        layoutNav();

        // 6. 视图标题与正文区域
        viewPadX = narrow ? 6 : 10;
        int padTop = 6;
        int padBottom = 3;
        int contentW = Math.max(60, viewW - viewPadX * 2);
        Component titleComp;
        String subtitle;
        if (side == Side.PLAYER) {
            titleComp = Component.translatable(playerCategory.titleKey);
            subtitle = playerCategorySubtitle(playerCategory);
        } else {
            titleComp = serverPanel.title();
            subtitle = serverPanel.subtitle().getString();
        }
        String titleStr = titleComp.getString();
        titleY = viewY + padTop;
        int inlineNeed = font.width(titleStr) + 12 + (subtitle.isEmpty() ? 0 : font.width(subtitle));
        if (!subtitle.isEmpty() && inlineNeed <= contentW) {
            subtitleInline = true;
            titleLines = List.of(titleStr);
            subtitleLines = List.of(subtitle);
            titleHeight = font.lineHeight + 6;
        } else {
            subtitleInline = false;
            titleLines = SetupUi.wrapText(font, titleStr, contentW);
            subtitleLines = subtitle.isEmpty() ? List.of() : SetupUi.wrapText(font, subtitle, contentW);
            titleHeight = titleLines.size() * font.lineHeight
                    + (subtitleLines.isEmpty() ? 0 : 2 + subtitleLines.size() * font.lineHeight) + 6;
        }
        titleBorderY = titleY + titleHeight;
        bodyX = viewX + viewPadX;
        bodyY = titleBorderY + 6;
        bodyW = contentW;
        bodyH = Math.max(20, viewY + viewH - padBottom - bodyY);
        bodyRect = new Rect(bodyX, bodyY, bodyW, bodyH);

        // 7. 当前内容布局
        layoutContent();

        // 8. 确认框布局
        if (dialogOpen) {
            layoutDialog();
        } else {
            dialogRect = Rect.EMPTY;
            dialogCloseRect = Rect.EMPTY;
            dialogCancelRect = Rect.EMPTY;
            dialogDiscardRect = Rect.EMPTY;
            dialogYesRect = Rect.EMPTY;
        }

        // 清理已失效的 content 焦点
        if (!dialogOpen && "content".equals(focusedKey) && !activePanelHasFocus()) {
            focusedKey = null;
        }
        syncPromptBoxFocus();
    }

    private int footerStatusX;
    private int footerStatusY;
    private int footerStatusColor;
    private SetupUi.Icon footerStatusIcon;
    private int footerStatusMaxW;
    private String footerStatusText = "";
    private String brandMaidShown = "";

    private String playerCategorySubtitle(PlayerCategory category) {
        return switch (category) {
            case CHAT -> "";
            case PROMPTS -> Component.translatable(PREFIX + "category.prompts.subtitle").getString();
            case CONTEXT -> Component.translatable(PREFIX + "category.context.subtitle").getString();
            case REUSE -> Component.translatable(PREFIX + "category.reuse.subtitle").getString();
        };
    }

    private void layoutNav() {
        List<NavItem> result = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        List<SetupUi.Icon> icons = new ArrayList<>();
        List<String> tooltips = new ArrayList<>();
        String selectedKey;
        if (side == Side.PLAYER) {
            for (PlayerCategory c : PlayerCategory.values()) {
                keys.add(c.key);
                labels.add(Component.translatable(c.titleKey).getString());
                icons.add(c.icon);
                tooltips.add(Component.translatable(c.tooltipKey).getString());
            }
            selectedKey = playerCategory.key;
        } else {
            for (ServerSettingsPanel.ServerCategory c : ServerSettingsPanel.ServerCategory.values()) {
                keys.add(c.key);
                labels.add(Component.translatable(c.titleKey).getString());
                icons.add(c.icon);
                tooltips.add("");
            }
            selectedKey = serverPanel.category().key;
        }
        int count = keys.size();
        int[] starts = new int[count];
        int[] sizes = new int[count];
        int contentEnd = 0;
        if (narrow) {
            int x = 4;
            int h = 20;
            int y = navY + (navH - h) / 2;
            int total = 8;
            for (int i = 0; i < count; i++) {
                int w = 8 + 4 + font.width(labels.get(i)) + 14;
                starts[i] = total;
                sizes[i] = w;
                total += w + 3;
                contentEnd = starts[i] + sizes[i];
            }
            // 条目相对 navX 的位置为 4 + start + navScroll，可见范围 [navX, navX + navW]
            int maxScroll = Math.max(0, contentEnd + 4 - navW);
            if (navEnsurePending) {
                int sel = keys.indexOf(selectedKey);
                if (sel >= 0) {
                    int s = starts[sel];
                    int e = s + sizes[sel];
                    if (s + navScroll < 0) {
                        navScroll = -s;
                    } else if (e + navScroll > navW - 4) {
                        navScroll = navW - 4 - e;
                    }
                }
            }
            navScroll = Math.max(-maxScroll, Math.min(0, navScroll));
            this.navMaxScroll = maxScroll;
            for (int i = 0; i < count; i++) {
                int sx = navX + 4 + starts[i] + navScroll;
                Rect rect = new Rect(sx, y, sizes[i], h);
                result.add(new NavItem(keys.get(i), labels.get(i), icons.get(i), tooltips.get(i),
                        keys.get(i).equals(selectedKey), rect));
            }
        } else {
            int baseY = navY + navTitleH;
            int h = 22;
            int x = navX + 4;
            int w = Math.max(30, navW - 8);
            int total = navTitleH;
            int gap = 2;
            for (int i = 0; i < count; i++) {
                starts[i] = total;
                sizes[i] = h;
                total += h + gap;
                contentEnd = starts[i] + sizes[i];
            }
            // 条目相对 navY 的位置为 start + navScroll，可见范围 [navY + navTitleH, navY + navH]
            int maxScroll = Math.max(0, contentEnd - navH);
            if (navEnsurePending) {
                int sel = keys.indexOf(selectedKey);
                if (sel >= 0) {
                    int s = starts[sel];
                    int e = s + sizes[sel];
                    if (s + navScroll < navTitleH) {
                        navScroll = navTitleH - s;
                    } else if (e + navScroll > navH) {
                        navScroll = navH - e;
                    }
                }
            }
            navScroll = Math.max(-maxScroll, Math.min(0, navScroll));
            this.navMaxScroll = maxScroll;
            for (int i = 0; i < count; i++) {
                int sy = navY + starts[i] + navScroll;
                Rect rect = new Rect(x, sy, w, h);
                result.add(new NavItem(keys.get(i), labels.get(i), icons.get(i), tooltips.get(i),
                        keys.get(i).equals(selectedKey), rect));
            }
        }
        navItems = result;
        navEnsurePending = false;
    }

    /** 键盘 Tab 聚焦分类项时只把该目标移入视野，不改动当前选中分类 */
    private void scrollNavItemIntoView(String key) {
        NavItem target = null;
        for (NavItem item : navItems) {
            if (item.key().equals(key)) {
                target = item;
                break;
            }
        }
        if (target == null) {
            return;
        }
        int dx = 0;
        int dy = 0;
        if (narrow) {
            int left = navX + 4;
            int right = navX + navW;
            if (target.rect().x < left) {
                dx = left - target.rect().x;
            } else if (target.rect().x + target.rect().w > right) {
                dx = right - (target.rect().x + target.rect().w);
            }
        } else {
            int top = navY + navTitleH;
            int bottom = navY + navH;
            if (target.rect().y < top) {
                dy = top - target.rect().y;
            } else if (target.rect().y + target.rect().h > bottom) {
                dy = bottom - (target.rect().y + target.rect().h);
            }
        }
        if (dx != 0 || dy != 0) {
            navScroll += dx + dy;
            navScroll = clampNavScrollForCurrent();
            layoutNav();
        }
    }

    private int clampNavScroll(int value) {
        // 具体范围在 layoutNav 内按内容长度重新钳制；这里只做符号约束
        return Math.min(0, value);
    }

    /** 分类导航的实际可见区：纵向排除标题区，窄屏横向整行可见 */
    private Rect navViewport() {
        if (narrow) {
            return new Rect(navX, navY, navW, navH);
        }
        return new Rect(navX, navY + navTitleH, navW - 2, navH - navTitleH);
    }

    private boolean navItemHover(NavItem item, double mouseX, double mouseY) {
        return navViewport().contains(mouseX, mouseY) && item.rect().contains(mouseX, mouseY);
    }

    private void layoutContent() {
        emptyRects(chatGlobalRects);
        emptyRects(chatSingleRects);
        emptyRects(chatLabelRects);
        chatBubbleRect = Rect.EMPTY;
        chatBubbleLabelRect = Rect.EMPTY;
        if (side == Side.SERVER) {
            serverPanel.layout(bodyX, bodyY, bodyW, bodyH);
            return;
        }
        switch (playerCategory) {
            case CHAT -> layoutChat();
            case PROMPTS -> layoutPrompts();
            case CONTEXT -> environmentContextPanel.layout(bodyX, bodyY, bodyW, bodyH);
            case REUSE -> reusePanel.layout(bodyX, bodyY, bodyW, bodyH);
        }
    }

    private static Rect[] emptyRects(Rect[] arr) {
        for (int i = 0; i < arr.length; i++) {
            arr[i] = Rect.EMPTY;
        }
        return arr;
    }

    private void layoutChat() {
        chatBody = bodyRect;
        int rowW = Math.max(80, bodyW - 10);
        chatRowW = rowW;
        int labelX = bodyX + 2;
        int gap = 4;
        int colW = Math.max(40, Math.min(74, (int) Math.round(rowW * 0.26)));
        int labelW = Math.max(40, rowW - colW * 2 - gap * 2);
        int col1X = labelX + labelW + gap;
        int col2X = col1X + colW + gap;
        int headH = font.lineHeight + 5;
        int rowH = 24;
        int localTitleH = font.lineHeight + 5;
        int localRowH = 22;
        String note = Component.translatable(PREFIX + "chat.local.note").getString();
        int noteH = SetupUi.wrappedHeight(font, note, rowW - 2);
        int total = headH + 4 * rowH + 5 + localTitleH + localRowH + 3 + noteH + 4;
        chatMaxScroll = Math.max(0, total - bodyH);
        chatScroll = Math.max(0, Math.min(chatScroll, chatMaxScroll));
        int y = bodyY - chatScroll;
        chatHeaderLabelRect = new Rect(labelX, y, labelW, headH);
        chatHeaderGlobalRect = new Rect(col1X, y, colW, headH);
        chatHeaderMaidRect = new Rect(col2X, y, colW, headH);
        y += headH;
        for (int i = 0; i < 4; i++) {
            int ry = y + i * rowH;
            chatLabelRects[i] = new Rect(labelX, ry, labelW, rowH);
            int by = ry + (rowH - BUTTON_HEIGHT) / 2;
            chatGlobalRects[i] = new Rect(col1X, by, colW, BUTTON_HEIGHT);
            chatSingleRects[i] = new Rect(col2X, by, colW, BUTTON_HEIGHT);
        }
        y += 4 * rowH + 5;
        chatLocalTitleRect = new Rect(labelX, y, rowW, localTitleH);
        y += localTitleH;
        chatBubbleLabelRect = new Rect(labelX, y, labelW, localRowH);
        chatBubbleRect = new Rect(col1X, y + (localRowH - BUTTON_HEIGHT) / 2, colW, BUTTON_HEIGHT);
        y += localRowH + 3;
        chatNoteRect = new Rect(labelX, y, rowW - 2, noteH);
        chatScrollTrack = new Rect(bodyX + bodyW - 7, bodyY, 6, bodyH);
        updateChatScrollThumb();
    }

    private void layoutPrompts() {
        int rowW = Math.max(80, bodyW - 10);
        // 输入框固定在正文宽内，右侧依次留出内滚动条 8 像素、间隔 1 像素和整页滚动条
        int boxW = Math.max(1, bodyW - 18);
        String globalTitle = Component.translatable(PREFIX + "custom_prompt.global_title").getString();
        String maidTitle = Component.translatable(PREFIX + "custom_prompt.maid_title", maidName()).getString();
        String hint = overrideHintText();
        int captionH = font.lineHeight + 3;
        int boxSectionH = captionH + PROMPT_BOX_HEIGHT + font.lineHeight + 6;
        int overrideH = BUTTON_HEIGHT;
        int hintH = hint.isEmpty() ? 0 : SetupUi.wrappedHeight(font, hint, rowW - 4) + 2;
        int total = 2 + boxSectionH * 2 + 4 + overrideH + 4 + hintH + 4;
        promptMaxScroll = Math.max(0, total - bodyH);
        promptScroll = Math.max(0, Math.min(promptScroll, promptMaxScroll));
        int x = bodyX + 2;
        int y = bodyY - promptScroll + 2;

        promptGlobalCaptionRect = new Rect(x, y, rowW, captionH);
        y += captionH;
        promptGlobalBoxRect = new Rect(x, y, boxW, PROMPT_BOX_HEIGHT);
        ensurePromptBox(true, boxW, x, y);
        y += PROMPT_BOX_HEIGHT + font.lineHeight + 6;

        promptMaidCaptionRect = new Rect(x, y, rowW, captionH);
        y += captionH;
        promptMaidBoxRect = new Rect(x, y, boxW, PROMPT_BOX_HEIGHT);
        ensurePromptBox(false, boxW, x, y);
        y += PROMPT_BOX_HEIGHT + font.lineHeight + 6 + 4;

        promptOverrideRect = new Rect(x, y, rowW, overrideH);
        y += overrideH + 4;
        promptHintRect = hintH == 0 ? Rect.EMPTY : new Rect(x + 2, y, rowW - 4, hintH - 2);

        promptScrollTrack = new Rect(bodyX + bodyW - 7, bodyY, 6, bodyH);
        updatePromptScrollThumb();
    }

    /** 同宽只更新位置与显示状态；宽度变化时重建控件以获得正确换行宽度 */
    private void ensurePromptBox(boolean global, int width, int x, int y) {
        GuardedMultiLineEditBox box = global ? globalPromptBox : maidPromptBox;
        if (box.getWidth() != width) {
            box = rebuildPromptBox(global, width);
            if (global) {
                globalPromptBox = box;
            } else {
                maidPromptBox = box;
            }
        }
        box.setX(x);
        box.setY(y);
        box.setEditable(promptEditable());
    }

    /** 重建单个输入框：搬运原文、光标、选区锚点、焦点与内部滚动，全程屏蔽监听 */
    private GuardedMultiLineEditBox rebuildPromptBox(boolean global, int width) {
        GuardedMultiLineEditBox old = global ? globalPromptBox : maidPromptBox;
        if (promptDragBox == old) {
            endPromptDrag();
        }
        String value = old.getValue();
        boolean oldFocused = old.isFocused();
        MultilineTextField oldField = ((MultiLineEditBoxAccessor) old).maid_self_talk$textField();
        int cursor = oldField.cursor();
        int anchor = ((MultilineTextFieldAccessor) oldField).maid_self_talk$selectCursor();
        double oldScroll = old.getScrollAmountInternal();
        boolean editable = promptEditable();
        boolean shouldFocus = oldFocused
                && (global ? "prompt.global" : "prompt.maid").equals(focusedKey) && editable;
        boolean previousSuspend = suspendPromptListener;
        suspendPromptListener = true;
        GuardedMultiLineEditBox box = createPromptBox(global, this.font, width);
        box.setX(old.getX());
        box.setY(old.getY());
        box.setValue(value);
        MultilineTextField newField = ((MultiLineEditBoxAccessor) box).maid_self_talk$textField();
        newField.setSelecting(false);
        newField.seekCursor(Whence.ABSOLUTE, anchor);
        if (cursor != anchor) {
            newField.setSelecting(true);
            newField.seekCursor(Whence.ABSOLUTE, cursor);
            newField.setSelecting(false);
        }
        box.setEditable(editable);
        box.setFocused(shouldFocus);
        if (!shouldFocus) {
            box.setScrollAmountInternal(oldScroll);
        }
        suspendPromptListener = previousSuspend;
        return box;
    }

    private void endPromptDrag() {
        if (promptDragBox != null) {
            GuardedMultiLineEditBox box = promptDragBox;
            promptDragBox = null;
            box.stopScrolling();
        }
    }

    private static Rect innerScrollbarRect(Rect boxRect) {
        return new Rect(boxRect.x + boxRect.w, boxRect.y, 8, boxRect.h);
    }

    /** 框体正文或已显示的内滚动条是否命中（按正文可见区裁剪） */
    private boolean promptBoxAreaHit(GuardedMultiLineEditBox box, Rect boxRect, double mouseX, double mouseY) {
        if (!bodyRect.contains(mouseX, mouseY)) {
            return false;
        }
        if (boxRect.contains(mouseX, mouseY)) {
            return true;
        }
        return box.isScrollbarShown() && innerScrollbarRect(boxRect).contains(mouseX, mouseY);
    }

    private String overrideHintText() {
        if (!promptLoaded || !promptAdminEnabled || !overrideEnabled) {
            return "";
        }
        String global = globalPromptBox.getValue();
        if (global == null || global.trim().isEmpty()) {
            return "";
        }
        return Component.translatable(PREFIX + "custom_prompt.overridden_hint", maidName()).getString();
    }

    private void updateChatScrollThumb() {
        if (chatMaxScroll <= 0) {
            chatScrollThumb = Rect.EMPTY;
            return;
        }
        int trackH = Math.max(1, chatBody.h);
        int thumbH = Math.max(14, trackH * trackH / (trackH + chatMaxScroll));
        int range = trackH - thumbH;
        int ty = chatBody.y + (range <= 0 ? 0 : chatScroll * range / chatMaxScroll);
        chatScrollThumb = new Rect(chatScrollTrack.x + 1, ty, 4, thumbH);
    }

    private void updatePromptScrollThumb() {
        if (promptMaxScroll <= 0) {
            promptScrollThumb = Rect.EMPTY;
            return;
        }
        int trackH = Math.max(1, bodyH);
        int thumbH = Math.max(14, trackH * trackH / (trackH + promptMaxScroll));
        int range = trackH - thumbH;
        int ty = bodyY + (range <= 0 ? 0 : promptScroll * range / promptMaxScroll);
        promptScrollThumb = new Rect(promptScrollTrack.x + 1, ty, 4, thumbH);
    }

    private int scrollFromThumbY(Rect track, Rect thumb, double mouseY, int grab) {
        int range = track.h - thumb.h;
        if (range <= 0) {
            return 0;
        }
        return (int) Math.round((mouseY - grab - track.y) * (double) (scrollDragKind == 1 ? chatMaxScroll : promptMaxScroll) / range);
    }

    private void layoutDialog() {
        int maxDialogW = Math.min(320, Math.max(180, frameW - 16));
        int padding = 10;
        int headerH = 26;
        boolean hasButtons = true;
        int innerW = Math.max(100, maxDialogW - padding * 2);
        String message = dialogMessage();
        dialogMessageLines = SetupUi.wrapText(font, message, innerW);
        String cancel = Component.translatable(PREFIX + "dialog.cancel").getString();
        String discard = Component.translatable(PREFIX + "dialog.discard").getString();
        String yes = Component.translatable(PREFIX + (dialogExternal ? "dialog.yes_save" : "dialog.yes_save_leave")).getString();
        int cancelW = Math.max(48, font.width(cancel) + 16);
        int discardW = Math.max(56, font.width(discard) + 16);
        int yesW = Math.max(64, font.width(yes) + 16);
        int buttonsW = cancelW + discardW + yesW + 8;
        int dialogW = Math.max(maxDialogW - padding * 2, buttonsW);
        dialogW = Math.min(dialogW, Math.max(120, width - 16));
        innerW = Math.max(80, dialogW - padding * 2);
        dialogMessageLines = SetupUi.wrapText(font, message, innerW);
        int msgH = dialogMessageLines.size() * font.lineHeight;
        int dialogH = headerH + padding + msgH + 16 + BUTTON_HEIGHT + padding;
        if (dialogH > height - 12) {
            dialogH = Math.max(80, height - 12);
        }
        int dx = (width - dialogW) / 2;
        int dy = (height - dialogH) / 2;
        dialogRect = new Rect(dx, dy, dialogW, dialogH);
        dialogCloseRect = new Rect(dx + dialogW - 8 - 18, dy + (headerH - 18) / 2, 18, 18);
        int by = dy + dialogH - padding - BUTTON_HEIGHT;
        int bx = dx + dialogW - padding - yesW;
        dialogYesRect = new Rect(bx, by, yesW, BUTTON_HEIGHT);
        bx -= 4 + discardW;
        dialogDiscardRect = new Rect(bx, by, discardW, BUTTON_HEIGHT);
        bx -= 4 + cancelW;
        dialogCancelRect = new Rect(bx, by, cancelW, BUTTON_HEIGHT);
    }

    private String dialogMessage() {
        if (dialogInvalid) {
            return Component.translatable(PREFIX + "dialog.message_invalid").getString();
        }
        if (dialogExternal) {
            return Component.translatable(PREFIX + "dialog.message_external").getString();
        }
        return Component.translatable(PREFIX + "dialog.message").getString();
    }

    // ===== 提示与状态 =====

    private Hint playerHint() {
        if (side != Side.PLAYER) {
            return null;
        }
        if (playerCategory != PlayerCategory.CHAT) {
            if (!selfLoaded || (playerCategory == PlayerCategory.PROMPTS && !promptLoaded)) {
                return new Hint(SetupUi.Icon.INFO,
                        Component.translatable(PREFIX + "hint.loading").getString(), SetupUi.C_MUTED);
            }
            if (!adminEnabled) {
                return new Hint(SetupUi.Icon.LOCK,
                        Component.translatable(PREFIX + "reuse.locked_warning").getString(), SetupUi.C_GOLD);
            }
            return switch (playerCategory) {
                case PROMPTS -> new Hint(SetupUi.Icon.INFO,
                        Component.translatable(PREFIX + "hint.prompts_empty").getString(), SetupUi.C_MUTED);
                case CONTEXT -> new Hint(SetupUi.Icon.INFO,
                        Component.translatable(PREFIX + "hint.context_tip").getString(), SetupUi.C_MUTED);
                case REUSE -> new Hint(SetupUi.Icon.INFO,
                        Component.translatable(PREFIX + "hint.reuse_experimental").getString(), SetupUi.C_GOLD);
                default -> new Hint(SetupUi.Icon.INFO, "", SetupUi.C_MUTED);
            };
        }
        if (!selfLoaded || !interLoaded || !sleepLoaded || !toolLoaded) {
            return new Hint(SetupUi.Icon.INFO,
                    Component.translatable(PREFIX + "hint.loading").getString(), SetupUi.C_MUTED);
        }
        if (!adminEnabled) {
            return new Hint(SetupUi.Icon.LOCK,
                    Component.translatable(PREFIX + "hint.admin_limited").getString(), SetupUi.C_GOLD);
        }
        if (!globalEnabled || !interGlobalEnabled) {
            String feature;
            if (!globalEnabled && !interGlobalEnabled) {
                feature = Component.translatable(PREFIX + "hint.feature.both").getString();
            } else if (!globalEnabled) {
                feature = Component.translatable(PREFIX + "hint.feature.self").getString();
            } else {
                feature = Component.translatable(PREFIX + "hint.feature.inter").getString();
            }
            return new Hint(SetupUi.Icon.LOCK,
                    Component.translatable(PREFIX + "hint.all_disabled", feature).getString(), SetupUi.C_GOLD);
        }
        if (!infoHasSnapshot) {
            return new Hint(SetupUi.Icon.INFO,
                    Component.translatable(PREFIX + "hint.loading").getString(), SetupUi.C_MUTED);
        }
        if (!infoEnabledConfirmed) {
            return new Hint(SetupUi.Icon.INFO,
                    Component.translatable(PREFIX + "hint.server_disabled").getString(), SetupUi.C_GOLD);
        }
        if (!toolFeatureEnabled) {
            return new Hint(SetupUi.Icon.LOCK,
                    Component.translatable(PREFIX + "hint.tool_disabled").getString(), SetupUi.C_GOLD);
        }
        if (!toolGlobalEnabled) {
            return new Hint(SetupUi.Icon.LOCK,
                    Component.translatable(PREFIX + "hint.tool_off", maidName()).getString(), SetupUi.C_MUTED);
        }
        if (sleepGlobalEnabled) {
            return new Hint(SetupUi.Icon.INFO,
                    Component.translatable(PREFIX + "hint.sleep_quiet").getString(), SetupUi.C_MUTED);
        }
        return new Hint(SetupUi.Icon.CHECK,
                Component.translatable(PREFIX + "hint.saved").getString(), SetupUi.C_GREEN);
    }

    private record FeatureState(boolean value, boolean enabled, boolean locked, String reason, String helpKey,
                                Object[] helpArgs) {
    }

    private static final String[] FEATURE_KEYS = {"self", "inter", "sleep", "tool"};

    private FeatureState featureState(int feature, boolean single) {
        boolean loaded;
        boolean adminGated = feature != 2;
        String adminReason = null;
        String toolReason = null;
        if (feature == 0) {
            loaded = selfLoaded;
        } else if (feature == 1) {
            loaded = interLoaded;
        } else if (feature == 2) {
            loaded = sleepLoaded;
        } else {
            loaded = toolLoaded;
        }
        if (!loaded) {
            return new FeatureState(featureDisplayValue(feature, single), false, true,
                    Component.translatable(PREFIX + "hint.loading").getString(), null, null);
        }
        if (adminGated && !adminEnabled) {
            adminReason = Component.translatable(PREFIX + "reuse.locked_warning").getString();
        }
        if (feature == 3 && !toolFeatureEnabled) {
            toolReason = Component.translatable(PREFIX + "chat.reason.tool_disabled").getString();
        }
        boolean value = featureDisplayValue(feature, single);
        String reason = null;
        if (adminGated && adminReason != null) {
            reason = adminReason;
        } else if (feature == 3 && toolReason != null) {
            reason = toolReason;
        }
        boolean enabled;
        if (!single) {
            if (feature == 2) {
                enabled = sleepLoaded;
            } else if (feature == 3) {
                enabled = toolLoaded && adminEnabled && toolFeatureEnabled;
            } else {
                enabled = loaded && adminEnabled;
            }
        } else {
            if (feature == 2) {
                if (sleepGlobalEnabled) {
                    reason = reason == null
                            ? Component.translatable(PREFIX + "chat.reason.sleep_global_on").getString()
                            : reason;
                    enabled = false;
                } else {
                    enabled = sleepLoaded;
                }
            } else {
                boolean globalOn = featureGlobalValue(feature);
                if (reason == null && !globalOn) {
                    if (feature == 3) {
                        reason = Component.translatable(PREFIX + "hint.tool_off", maidName()).getString();
                    } else {
                        reason = Component.translatable(PREFIX + "chat.reason.global_off").getString();
                    }
                }
                enabled = loaded && adminEnabled && (feature != 3 || toolFeatureEnabled) && globalOn;
            }
        }
        if (reason != null) {
            enabled = false;
        }
        String helpKey = PREFIX + "chat.feature." + FEATURE_KEYS[feature] + (single ? ".single_tooltip" : ".global_tooltip");
        Object[] args = (single || feature == 0 || feature == 3 ? new Object[]{maidName()} : new Object[0]);
        if (feature == 3 && single) {
            args = new Object[]{maidName()};
        } else if (feature == 0 && single) {
            args = new Object[]{maidName()};
        } else if (feature == 1 && single) {
            args = new Object[]{maidName()};
        } else if (feature == 2 && single) {
            args = new Object[]{maidName()};
        } else {
            args = new Object[0];
        }
        return new FeatureState(value, enabled, reason != null, reason, helpKey, args);
    }

    private boolean featureGlobalValue(int feature) {
        return switch (feature) {
            case 0 -> globalEnabled;
            case 1 -> interGlobalEnabled;
            case 2 -> sleepGlobalEnabled;
            default -> toolGlobalEnabled;
        };
    }

    private boolean featureDisplayValue(int feature, boolean single) {
        if (!single) {
            return featureGlobalValue(feature);
        }
        if (feature == 2) {
            return sleepGlobalEnabled || sleepMaidEnabled;
        }
        boolean globalOn = featureGlobalValue(feature);
        if (!globalOn) {
            return false;
        }
        return switch (feature) {
            case 0 -> maidEnabled;
            case 1 -> interMaidEnabled;
            default -> toolMaidEnabled;
        };
    }

    private boolean serverBlocked() {
        // 首次/普通读取未回包时允许离开并作废会话；只有已提交保存及其超时补查期间禁止离开
        return side == Side.SERVER && serverPanel.isOpen() && serverPanel.isAwaiting()
                && serverPanel.isSaveInFlight();
    }

    // ===== 焦点 =====

    private boolean isPromptFocus(String key) {
        return "prompt.global".equals(key) || "prompt.maid".equals(key);
    }

    private void syncPromptBoxFocus() {
        boolean global = "prompt.global".equals(focusedKey) && promptEditable();
        boolean maidFocus = "prompt.maid".equals(focusedKey) && promptEditable();
        if (promptDragBox != null
                && !(global && promptDragBox == globalPromptBox)
                && !(maidFocus && promptDragBox == maidPromptBox)) {
            endPromptDrag();
        }
        globalPromptBox.setFocused(global);
        maidPromptBox.setFocused(maidFocus);
    }

    private void focusPrompt(String key) {
        if (!isPromptFocus(key)) {
            return;
        }
        if (isPromptFocus(focusedKey) && !focusedKey.equals(key)) {
            flushPromptEdits();
        }
        focusedKey = key;
        syncPromptBoxFocus();
    }

    private boolean activePanelHasFocus() {
        if (side == Side.SERVER) {
            return serverPanel.hasFocus();
        }
        if (playerCategory == PlayerCategory.CONTEXT) {
            return environmentContextPanel.hasFocus();
        }
        if (playerCategory == PlayerCategory.REUSE) {
            return reusePanel.hasFocus();
        }
        return false;
    }

    private boolean activePanelIsTextInput() {
        if (side == Side.SERVER) {
            return serverPanel.hasFocus() && serverPanel.isTextInputFocused();
        }
        if (playerCategory == PlayerCategory.CONTEXT) {
            return environmentContextPanel.hasFocus() && environmentContextPanel.isTextInputFocused();
        }
        if (playerCategory == PlayerCategory.REUSE) {
            return reusePanel.hasFocus() && reusePanel.isTextInputFocused();
        }
        return false;
    }

    private void clearActivePanelFocus() {
        if (side == Side.SERVER) {
            serverPanel.clearFocus();
        } else if (playerCategory == PlayerCategory.CONTEXT) {
            environmentContextPanel.clearFocus();
        } else if (playerCategory == PlayerCategory.REUSE) {
            reusePanel.clearFocus();
        }
    }

    private void clearAllFocus() {
        if (isPromptFocus(focusedKey)) {
            flushPromptEdits();
        }
        focusedKey = null;
        syncPromptBoxFocus();
        environmentContextPanel.clearFocus();
        reusePanel.clearFocus();
        serverPanel.clearFocus();
        scrollDragKind = 0;
        endPromptDrag();
    }

    private List<String> outerFocusList() {
        List<String> keys = new ArrayList<>();
        boolean blocked = serverBlocked() || (side == Side.SERVER && serverPanel.isSaveUnconfirmed());
        if (!blocked) {
            keys.add("tab.player");
            keys.add("tab.server");
            keys.add("close");
        }
        for (NavItem item : navItems) {
            keys.add("nav:" + item.key());
        }
        if (side == Side.PLAYER) {
            if (playerCategory == PlayerCategory.CHAT) {
                for (int i = 0; i < 4; i++) {
                    if (featureState(i, false).enabled()) {
                        keys.add("chat:" + i + ":0");
                    }
                    if (featureState(i, true).enabled()) {
                        keys.add("chat:" + i + ":1");
                    }
                }
                keys.add("chat:bubble");
            } else if (playerCategory == PlayerCategory.PROMPTS) {
                if (promptEditable()) {
                    keys.add("prompt.global");
                    keys.add("prompt.maid");
                    keys.add("prompt.override");
                }
            } else {
                keys.add("content");
            }
        } else {
            keys.add("content");
        }
        if (!blocked) {
            if (side == Side.PLAYER) {
                keys.add("footer.complete");
            } else if (serverPanel.isOpen()) {
                if (serverPanel.canUndo()) {
                    keys.add("footer.undo");
                }
                if (serverPanel.canApply()) {
                    keys.add("footer.apply");
                }
            }
        }
        return keys;
    }

    private void ensureFocusVisible(String key) {
        if (key == null) {
            return;
        }
        if ("chat:bubble".equals(key)) {
            ensureBodyVisible(chatBubbleRect.y, chatBubbleRect.y + chatBubbleRect.h, true);
            return;
        }
        if (key.startsWith("chat:")) {
            String[] parts = key.split(":");
            if (parts.length >= 3) {
                try {
                    int feature = Integer.parseInt(parts[1]);
                    boolean single = "1".equals(parts[2]);
                    Rect r = single ? chatSingleRects[feature] : chatGlobalRects[feature];
                    ensureBodyVisible(r.y, r.y + r.h, true);
                } catch (NumberFormatException ignored) {
                }
            }
            return;
        }
        if ("prompt.global".equals(key)) {
            ensureBodyVisible(promptGlobalCaptionRect.y, promptGlobalBoxRect.y + promptGlobalBoxRect.h, false);
        } else if ("prompt.maid".equals(key)) {
            ensureBodyVisible(promptMaidCaptionRect.y, promptMaidBoxRect.y + promptMaidBoxRect.h, false);
        } else if ("prompt.override".equals(key)) {
            ensureBodyVisible(promptOverrideRect.y, promptOverrideRect.y + promptOverrideRect.h, false);
        } else if (key.startsWith("nav:")) {
            scrollNavItemIntoView(key.substring("nav:".length()));
        }
    }

    private void ensureBodyVisible(int top, int bottom, boolean chat) {
        if (chat) {
            if (top < bodyY) {
                chatScroll = Math.max(0, chatScroll + (top - bodyY));
            } else if (bottom > bodyY + bodyH) {
                chatScroll = Math.min(chatMaxScroll, chatScroll + (bottom - (bodyY + bodyH)));
            }
            layoutChat();
        } else {
            if (top < bodyY) {
                promptScroll = Math.max(0, promptScroll + (top - bodyY));
            } else if (bottom > bodyY + bodyH) {
                promptScroll = Math.min(promptMaxScroll, promptScroll + (bottom - (bodyY + bodyH)));
            }
            layoutPrompts();
        }
    }

    private boolean tryFocusOuterKey(String key, boolean backward) {
        if ("content".equals(key)) {
            focusOuterChrome(key);
            boolean ok;
            if (side == Side.SERVER) {
                if (backward) {
                    serverPanel.focusLast();
                } else {
                    serverPanel.focusFirst();
                }
                ok = serverPanel.hasFocus();
            } else if (playerCategory == PlayerCategory.CONTEXT) {
                if (backward) {
                    environmentContextPanel.focusLast();
                } else {
                    environmentContextPanel.focusFirst();
                }
                ok = environmentContextPanel.hasFocus();
            } else {
                if (backward) {
                    reusePanel.focusLast();
                } else {
                    reusePanel.focusFirst();
                }
                ok = reusePanel.hasFocus();
            }
            if (!ok) {
                focusedKey = null;
            }
            return ok;
        }
        focusOuterChrome(key);
        focusedKey = key;
        syncPromptBoxFocus();
        ensureFocusVisible(key);
        return true;
    }

    private void focusOuterChrome(String key) {
        if (isPromptFocus(focusedKey)) {
            flushPromptEdits();
        }
        if (activePanelHasFocus()) {
            clearActivePanelFocus();
        }
        syncPromptBoxFocus();
        if ("content".equals(key)) {
            focusedKey = "content";
        }
    }

    private void moveFocusByTab(boolean shift) {
        if (dialogOpen) {
            moveDialogFocus(shift);
            return;
        }
        List<String> keys = outerFocusList();
        if (keys.isEmpty()) {
            clearAllFocus();
            return;
        }
        String current = focusedKey;
        int idx = current == null ? -1 : keys.indexOf(current);
        boolean inPanel = "content".equals(current) && activePanelHasFocus();
        if (inPanel) {
            boolean moved = moveActivePanelFocus(shift ? -1 : 1);
            if (moved) {
                return;
            }
            clearActivePanelFocus();
        }
        int step = shift ? -1 : 1;
        int pos = idx;
        if (idx < 0) {
            pos = shift ? 0 : -1;
        }
        for (int i = 0; i < keys.size(); i++) {
            pos = (pos + step + keys.size()) % keys.size();
            String key = keys.get(pos);
            if (tryFocusOuterKey(key, step < 0)) {
                return;
            }
        }
        clearAllFocus();
    }

    private boolean moveActivePanelFocus(int direction) {
        if (side == Side.SERVER) {
            return serverPanel.moveFocus(direction);
        }
        if (playerCategory == PlayerCategory.CONTEXT) {
            return environmentContextPanel.moveFocus(direction);
        }
        if (playerCategory == PlayerCategory.REUSE) {
            return reusePanel.moveFocus(direction);
        }
        return false;
    }

    private boolean activePanelKeyPressed(int keyCode, int scanCode, int modifiers) {
        if (side == Side.SERVER) {
            return serverPanel.keyPressed(keyCode, scanCode, modifiers);
        }
        if (playerCategory == PlayerCategory.CONTEXT) {
            return environmentContextPanel.keyPressed(keyCode, scanCode, modifiers);
        }
        if (playerCategory == PlayerCategory.REUSE) {
            return reusePanel.keyPressed(keyCode, scanCode, modifiers);
        }
        return false;
    }

    private boolean activePanelCharTyped(char cp, int modifiers) {
        if (side == Side.SERVER) {
            return serverPanel.charTyped(cp, modifiers);
        }
        if (playerCategory == PlayerCategory.CONTEXT) {
            return environmentContextPanel.charTyped(cp, modifiers);
        }
        if (playerCategory == PlayerCategory.REUSE) {
            return reusePanel.charTyped(cp, modifiers);
        }
        return false;
    }

    // ===== 离开、确认框与外部导航 =====

    private boolean serverCanConfirmSave() {
        return serverPanel.isOpen() && !dialogInvalid && serverPanel.canApply();
    }

    private boolean openServerLeaveDialog(boolean external, LeaveTarget target, String returnFocus) {
        if (dialogOpen || serverBlocked()) {
            return false;
        }
        if (!serverPanel.isOpen()) {
            return false;
        }
        if (serverPanel.isSaveUnconfirmed()) {
            if (external) {
                return false;
            }
            // 已超时未确认：允许明确离开，不撤销也不自动提交草稿
            serverPanel.close();
            performLeaveAfterServerClosed(target);
            return true;
        }
        dialogInvalid = serverPanel.hasErrors();
        if (!serverPanel.isDirtyForLeave() && !dialogInvalid) {
            serverPanel.close();
            performLeaveAfterServerClosed(target);
            return true;
        }
        dialogOpen = true;
        dialogExternal = external;
        dialogTarget = target;
        dialogReturnFocus = returnFocus;
        dialogFocus = "dialog.cancel";
        dialogMessageLines = List.of();
        setExternalFocusCleared();
        return true;
    }

    private void setExternalFocusCleared() {
        if (isPromptFocus(focusedKey)) {
            flushPromptEdits();
        }
        focusedKey = null;
        syncPromptBoxFocus();
    }

    private void cancelDialog() {
        dialogOpen = false;
        if (dialogReturnFocus != null) {
            if ("content".equals(dialogReturnFocus) && activePanelHasFocus()) {
                focusedKey = "content";
            } else if (!"content".equals(dialogReturnFocus)) {
                focusedKey = dialogReturnFocus;
            } else {
                focusedKey = null;
            }
        } else {
            focusedKey = null;
        }
        syncPromptBoxFocus();
    }

    private void dialogDiscard() {
        if (!dialogOpen || serverBlocked()) {
            return;
        }
        boolean external = dialogExternal;
        LeaveTarget target = dialogTarget;
        serverPanel.discardForLeave();
        dialogOpen = false;
        if (external) {
            focusedKey = null;
            updateLayout();
            return;
        }
        serverPanel.close();
        performLeaveAfterServerClosed(target);
    }

    private void dialogConfirmSave() {
        if (!dialogOpen || !serverCanConfirmSave()) {
            return;
        }
        boolean external = dialogExternal;
        LeaveTarget target = dialogTarget;
        dialogOpen = false;
        focusedKey = null;
        boolean started = serverPanel.beginSave(() -> {
            if (external) {
                // 外部导航：保存成功后留在当前页，等待再次点击外部页签
                focusedKey = null;
            } else {
                serverPanel.close();
                performLeaveAfterServerClosed(target);
            }
        });
        if (!started) {
            focusedKey = null;
        }
    }

    private void performLeaveAfterServerClosed(LeaveTarget target) {
        if (target == LeaveTarget.CLOSE) {
            finishCloseScreen();
            return;
        }
        // 回到玩家页：重查五组，并按当前玩家分类重新取得快照
        side = Side.PLAYER;
        contentScrollReset();
        focusedKey = null;
        clearAllFocus();
        requeryPlayerSettings();
        enterPlayerCategorySessions(playerCategory);
        if (!infoHasSnapshot && !infoActive) {
            // 首次服务器查询未取得 ENABLED 快照时补查，由它建立新会话
            startInfoQuery();
        }
        ensureNavSelectedVisible();
    }

    private void contentScrollReset() {
        chatScroll = 0;
        promptScroll = 0;
    }

    private void enterPlayerCategorySessions(PlayerCategory category) {
        if (category == PlayerCategory.CONTEXT) {
            if (!environmentContextPanel.isSessionOpen()) {
                environmentContextPanel.open();
            } else {
                environmentContextPanel.resetViewForReentry();
            }
            environmentContextPanel.clearSearch();
            reusePanel.close();
        } else if (category == PlayerCategory.REUSE) {
            if (!environmentContextPanel.isSessionOpen()) {
                environmentContextPanel.open();
            }
            environmentContextPanel.resetViewForReentry();
            environmentContextPanel.clearSearch();
            reusePanel.open(maid == null ? null : maid.getUUID());
        } else {
            if (environmentContextPanel.isSessionOpen()) {
                environmentContextPanel.clearSearch();
                environmentContextPanel.close();
            }
            reusePanel.close();
        }
    }

    /** 用于切页时的会话收束（不关闭新页） */
    private void leavePlayerCategory(PlayerCategory from, PlayerCategory to) {
        if (from == PlayerCategory.PROMPTS) {
            flushPromptEdits();
        }
        if (from == PlayerCategory.CONTEXT) {
            environmentContextPanel.clearSearch();
            environmentContextPanel.clearFocus();
            if (to != PlayerCategory.REUSE) {
                environmentContextPanel.close();
            }
        } else if (from == PlayerCategory.REUSE) {
            reusePanel.close();
            environmentContextPanel.clearSearch();
            environmentContextPanel.clearFocus();
            if (to != PlayerCategory.CONTEXT) {
                environmentContextPanel.close();
            }
        }
        if (to == PlayerCategory.REUSE && to != from) {
            if (!environmentContextPanel.isSessionOpen()) {
                environmentContextPanel.open();
            }
            reusePanel.open(maid == null ? null : maid.getUUID());
        } else if (to == PlayerCategory.CONTEXT && to != from) {
            if (!environmentContextPanel.isSessionOpen()) {
                environmentContextPanel.open();
            } else {
                environmentContextPanel.resetViewForReentry();
            }
            environmentContextPanel.clearSearch();
        }
    }

    private void switchPlayerCategory(PlayerCategory next) {
        if (next == playerCategory) {
            return;
        }
        PlayerCategory old = playerCategory;
        if (isPromptFocus(focusedKey)) {
            flushPromptEdits();
        }
        clearOuterFocusOnly();
        playerCategory = next;
        leavePlayerCategory(old, next);
        chatScroll = 0;
        promptScroll = 0;
        focusedKey = null;
        updateLayout();
        ensureNavSelectedVisible();
    }

    private void clearOuterFocusOnly() {
        focusedKey = null;
        syncPromptBoxFocus();
        environmentContextPanel.clearFocus();
        reusePanel.clearFocus();
        serverPanel.clearFocus();
    }

    private void switchSideToServer() {
        if (side == Side.SERVER) {
            return;
        }
        // 离开玩家页：结算 Prompt 与个人输入，结束环境/预制会话
        if (isPromptFocus(focusedKey)) {
            flushPromptEdits();
        }
        flushPromptEdits();
        reusePanel.close();
        environmentContextPanel.clearSearch();
        environmentContextPanel.clearFocus();
        environmentContextPanel.close();
        clearOuterFocusOnly();
        // 首页 ENABLED 查询作废，旧查询不能填入服务器会话
        if (infoActive) {
            infoActive = false;
            infoSessionId = null;
        }
        infoHasSnapshot = false;
        infoEnabledConfirmed = false;
        side = Side.SERVER;
        serverPanel.open();
        focusedKey = null;
        chatScroll = 0;
        promptScroll = 0;
        updateLayout();
        ensureNavSelectedVisible();
    }

    private void switchSideToPlayer() {
        if (side == Side.PLAYER) {
            return;
        }
        if (serverBlocked()) {
            return;
        }
        if (dialogOpen) {
            return;
        }
        if (openServerLeaveDialog(false, LeaveTarget.PLAYER_TAB, "tab.player")) {
            return;
        }
    }

    private void handleNavClick(String key) {
        if (side == Side.SERVER) {
            ServerSettingsPanel.ServerCategory cat = ServerSettingsPanel.categoryByKey(key);
            serverPanel.setCategory(cat);
            focusedKey = null;
            clearOuterFocusOnly();
            updateLayout();
            ensureNavSelectedVisible();
            return;
        }
        PlayerCategory cat = PlayerCategory.CHAT;
        for (PlayerCategory c : PlayerCategory.values()) {
            if (c.key.equals(key)) {
                cat = c;
                break;
            }
        }
        switchPlayerCategory(cat);
    }

    private void ensureNavSelectedVisible() {
        navEnsurePending = true;
        updateLayout();
    }

    private void requestClose() {
        if (closing) {
            return;
        }
        if (dialogOpen) {
            cancelDialog();
            return;
        }
        if (side == Side.SERVER) {
            if (serverBlocked()) {
                return;
            }
            if (openServerLeaveDialog(false, LeaveTarget.CLOSE, "close")) {
                return;
            }
            return;
        }
        finishCloseScreen();
    }

    private void finishCloseScreen() {
        if (closing) {
            return;
        }
        closing = true;
        cleanupForRemoval();
        Minecraft.getInstance().setScreen(parent);
    }

    private void cleanupForRemoval() {
        if (cleanedUp) {
            return;
        }
        cleanedUp = true;
        if (connected()) {
            flushPromptEdits();
        }
        if (reusePanel.isSessionOpen()) {
            reusePanel.close();
        }
        environmentContextPanel.close();
        serverPanel.close();
        environmentContextPanel.clearFocus();
        reusePanel.clearFocus();
        serverPanel.clearFocus();
        endPromptDrag();
        globalPromptBox.setFocused(false);
        maidPromptBox.setFocused(false);
        focusedKey = null;
        scrollDragKind = 0;
        dialogOpen = false;
    }

    @Override
    public void onClose() {
        requestClose();
    }

    /** 外部导航预检：只返回布尔值，不猜测目标 */
    boolean prepareForNavigation() {
        if (dialogOpen) {
            return false;
        }
        if (side == Side.SERVER) {
            if (serverBlocked() || serverPanel.isSaveUnconfirmed()) {
                return false;
            }
            if (serverPanel.isOpen() && (serverPanel.isDirtyForLeave() || serverPanel.hasErrors())) {
                openServerLeaveDialog(true, null, focusedKey);
                return false;
            }
            flushPromptEdits();
            reusePanel.prepareForNavigation();
            environmentContextPanel.clearFocus();
            serverPanel.clearFocus();
            focusedKey = null;
            syncPromptBoxFocus();
            return true;
        }
        flushPromptEdits();
        if (reusePanel.isSessionOpen()) {
            reusePanel.prepareForNavigation();
        }
        if (playerCategory == PlayerCategory.CONTEXT) {
            environmentContextPanel.clearSearch();
        }
        environmentContextPanel.clearFocus();
        serverPanel.clearFocus();
        focusedKey = null;
        syncPromptBoxFocus();
        return true;
    }

    // ===== 输入事件 =====

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        updateLayout();
        if (dialogOpen) {
            if (button == 0) {
                handleDialogClick(mouseX, mouseY, button);
            }
            return true;
        }
        boolean overExternal = isExternalArea(mouseX, mouseY);
        if (overExternal) {
            externalMouseDown = true;
            return super.mouseClicked(mouseX, mouseY, button);
        }
        // 自绘区域仅响应左键，右键与中键不触发任何自绘操作
        if (button != 0) {
            return true;
        }
        if (serverBlocked()) {
            if (bodyRect.contains(mouseX, mouseY)) {
                focusedKey = "content";
                serverPanel.mouseClicked(mouseX, mouseY, button);
                if (!serverPanel.hasFocus()) {
                    focusedKey = null;
                }
            }
            return true;
        }
        if (side == Side.SERVER && serverPanel.isSaveUnconfirmed()) {
            if (bodyRect.contains(mouseX, mouseY)) {
                focusedKey = "content";
                serverPanel.mouseClicked(mouseX, mouseY, button);
                if (!serverPanel.hasFocus()) {
                    focusedKey = null;
                }
            } else if (closeRect.contains(mouseX, mouseY)) {
                requestClose();
            }
            return true;
        }
        if (tabPlayerRect.contains(mouseX, mouseY)) {
            handleSideTabClick(Side.PLAYER);
            return true;
        }
        if (tabServerRect.contains(mouseX, mouseY)) {
            handleSideTabClick(Side.SERVER);
            return true;
        }
        if (closeRect.contains(mouseX, mouseY)) {
            requestClose();
            return true;
        }
        for (NavItem item : navItems) {
            if (navItemHover(item, mouseX, mouseY)) {
                handleNavClick(item.key());
                return true;
            }
        }
        if (footerCompleteRect.contains(mouseX, mouseY)) {
            if (side == Side.PLAYER) {
                requestClose();
            }
            return true;
        }
        if (footerUndoRect.contains(mouseX, mouseY)) {
            if (side == Side.SERVER && serverPanel.canUndo()) {
                serverPanel.undoChanges();
                if (focusedKey != null && !"content".equals(focusedKey)) {
                    focusedKey = null;
                }
            }
            return true;
        }
        if (footerApplyRect.contains(mouseX, mouseY)) {
            if (side == Side.SERVER && serverPanel.canApply()) {
                serverPanel.beginSave(null);
                focusedKey = null;
            }
            return true;
        }
        if (bodyRect.contains(mouseX, mouseY) || mouseInContentArea(mouseX, mouseY)) {
            handleContentClick(mouseX, mouseY, button);
            return true;
        }
        clearAllFocus();
        return true;
    }

    private void handleSideTabClick(Side target) {
        if (target == side) {
            return;
        }
        if (target == Side.SERVER) {
            switchSideToServer();
        } else {
            switchSideToPlayer();
        }
    }

    private boolean mouseInContentArea(double mouseX, double mouseY) {
        return mouseX >= viewX && mouseX < viewX + viewW && mouseY >= viewY && mouseY < viewY + viewH;
    }

    private void handleContentClick(double mouseX, double mouseY, int button) {
        if (side == Side.SERVER) {
            focusedKey = "content";
            serverPanel.mouseClicked(mouseX, mouseY, button);
            if (!serverPanel.hasFocus()) {
                focusedKey = null;
            }
            return;
        }
        if (playerCategory == PlayerCategory.CHAT) {
            handleChatClick(mouseX, mouseY, button);
            return;
        }
        if (playerCategory == PlayerCategory.PROMPTS) {
            handlePromptClick(mouseX, mouseY, button);
            return;
        }
        if (playerCategory == PlayerCategory.CONTEXT) {
            if (isPromptFocus(focusedKey)) {
                flushPromptEdits();
            }
            focusedKey = "content";
            environmentContextPanel.mouseClicked(mouseX, mouseY, button);
            if (!environmentContextPanel.hasFocus()) {
                focusedKey = null;
            }
            return;
        }
        if (playerCategory == PlayerCategory.REUSE) {
            if (isPromptFocus(focusedKey)) {
                flushPromptEdits();
            }
            focusedKey = "content";
            reusePanel.mouseClicked(mouseX, mouseY, button);
            if (!reusePanel.hasFocus()) {
                focusedKey = null;
            }
        }
    }

    private void handleChatClick(double mouseX, double mouseY, int button) {
        if (!chatBody.contains(mouseX, mouseY)) {
            clearAllFocus();
            return;
        }
        if (button == 0 && chatMaxScroll > 0 && chatScrollTrack.contains(mouseX, mouseY)) {
            scrollDragKind = 1;
            if (chatScrollThumb.contains(mouseX, mouseY)) {
                scrollDragGrab = (int) mouseY - chatScrollThumb.y;
            } else {
                chatScrollGrabAndJump(mouseY);
            }
            return;
        }
        for (int i = 0; i < 4; i++) {
            if (chatGlobalRects[i].contains(mouseX, mouseY)) {
                FeatureState st = featureState(i, false);
                if (st.enabled()) {
                    focusedKey = "chat:" + i + ":0";
                    toggleFeature(i, false);
                }
                return;
            }
            if (chatSingleRects[i].contains(mouseX, mouseY)) {
                FeatureState st = featureState(i, true);
                if (st.enabled()) {
                    focusedKey = "chat:" + i + ":1";
                    toggleFeature(i, true);
                }
                return;
            }
        }
        if (chatBubbleRect.contains(mouseX, mouseY)) {
            focusedKey = "chat:bubble";
            toggleWaitingBubbles();
            return;
        }
        clearAllFocus();
    }

    private void chatScrollGrabAndJump(double mouseY) {
        if (chatMaxScroll <= 0) {
            return;
        }
        int thumbH = chatScrollThumb.h;
        int range = chatBody.h - thumbH;
        if (range <= 0) {
            return;
        }
        scrollDragGrab = thumbH / 2;
        chatScroll = (int) Math.max(0, Math.min(chatMaxScroll,
                Math.round((mouseY - scrollDragGrab - chatBody.y) * (double) chatMaxScroll / range)));
        layoutChat();
    }

    private void handlePromptClick(double mouseX, double mouseY, int button) {
        if (!bodyRect.contains(mouseX, mouseY)) {
            clearAllFocus();
            return;
        }
        if (button == 0 && promptMaxScroll > 0 && promptScrollTrack.contains(mouseX, mouseY)) {
            scrollDragKind = 2;
            if (promptScrollThumb.contains(mouseX, mouseY)) {
                scrollDragGrab = (int) mouseY - promptScrollThumb.y;
            } else {
                int thumbH = promptScrollThumb.h;
                int range = bodyH - thumbH;
                if (range > 0) {
                    scrollDragGrab = thumbH / 2;
                    promptScroll = (int) Math.max(0, Math.min(promptMaxScroll,
                            Math.round((mouseY - scrollDragGrab - bodyY) * (double) promptMaxScroll / range)));
                    layoutPrompts();
                }
            }
            return;
        }
        if (promptBoxAreaHit(globalPromptBox, promptGlobalBoxRect, mouseX, mouseY)) {
            pressPromptBox(true, mouseX, mouseY, button);
            return;
        }
        if (promptBoxAreaHit(maidPromptBox, promptMaidBoxRect, mouseX, mouseY)) {
            pressPromptBox(false, mouseX, mouseY, button);
            return;
        }
        if (promptOverrideRect.contains(mouseX, mouseY)) {
            if (promptEditable()) {
                if (isPromptFocus(focusedKey)) {
                    flushPromptEdits();
                }
                focusedKey = "prompt.override";
                syncPromptBoxFocus();
                toggleOverride();
            }
            return;
        }
        if (isPromptFocus(focusedKey)) {
            flushPromptEdits();
        }
        clearAllFocus();
    }

    private void pressPromptBox(boolean global, double mouseX, double mouseY, int button) {
        if (!promptEditable()) {
            clearAllFocus();
            return;
        }
        GuardedMultiLineEditBox box = global ? globalPromptBox : maidPromptBox;
        focusPrompt(global ? "prompt.global" : "prompt.maid");
        scrollDragKind = 0;
        if (box.mouseClicked(mouseX, mouseY, button)) {
            promptDragBox = box;
        }
    }

    private void handleDialogClick(double mouseX, double mouseY, int button) {
        if (dialogCloseRect.contains(mouseX, mouseY)) {
            cancelDialog();
            return;
        }
        if (dialogCancelRect.contains(mouseX, mouseY)) {
            cancelDialog();
            return;
        }
        if (dialogDiscardRect.contains(mouseX, mouseY)) {
            dialogDiscard();
            return;
        }
        if (dialogYesRect.contains(mouseX, mouseY)) {
            if (serverCanConfirmSave()) {
                dialogConfirmSave();
            }
            return;
        }
        if (dialogRect.contains(mouseX, mouseY)) {
            return;
        }
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        updateLayout();
        if (externalMouseDown) {
            externalMouseDown = false;
            return super.mouseReleased(mouseX, mouseY, button);
        }
        if (dialogOpen) {
            return true;
        }
        // 自绘拖动仅由左键结束，其他按键的松开不能终止现有左键拖动
        if (button != 0) {
            return true;
        }
        if (promptDragBox != null) {
            GuardedMultiLineEditBox box = promptDragBox;
            box.mouseReleased(mouseX, mouseY, button);
            promptDragBox = null;
            return true;
        }
        if (scrollDragKind != 0) {
            scrollDragKind = 0;
            return true;
        }
        if (side == Side.PLAYER && playerCategory == PlayerCategory.PROMPTS) {
            return true;
        }
        if (side == Side.SERVER) {
            return serverPanel.mouseReleased(mouseX, mouseY, button);
        }
        if (side == Side.PLAYER && playerCategory == PlayerCategory.CONTEXT) {
            return environmentContextPanel.mouseReleased(mouseX, mouseY, button);
        }
        if (side == Side.PLAYER && playerCategory == PlayerCategory.REUSE) {
            return reusePanel.mouseReleased(mouseX, mouseY, button);
        }
        return false;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        updateLayout();
        if (externalMouseDown) {
            return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
        }
        if (dialogOpen) {
            return true;
        }
        // 自绘拖动仅由左键开始和延续，其他按键不能移动现有拖动
        if (button != 0) {
            return true;
        }
        if (promptDragBox != null) {
            promptDragBox.mouseDragged(mouseX, mouseY, button, dragX, dragY);
            return true;
        }
        if (scrollDragKind == 1 && chatMaxScroll > 0) {
            int range = chatBody.h - chatScrollThumb.h;
            if (range > 0) {
                chatScroll = (int) Math.max(0, Math.min(chatMaxScroll,
                        Math.round((mouseY - scrollDragGrab - chatBody.y) * (double) chatMaxScroll / range)));
                layoutChat();
            }
            return true;
        }
        if (scrollDragKind == 2 && promptMaxScroll > 0) {
            int range = bodyH - promptScrollThumb.h;
            if (range > 0) {
                promptScroll = (int) Math.max(0, Math.min(promptMaxScroll,
                        Math.round((mouseY - scrollDragGrab - bodyY) * (double) promptMaxScroll / range)));
                layoutPrompts();
            }
            return true;
        }
        if (side == Side.PLAYER && playerCategory == PlayerCategory.PROMPTS) {
            return true;
        }
        if (side == Side.SERVER) {
            return serverPanel.mouseDragged(mouseX, mouseY, button, dragX, dragY);
        }
        if (side == Side.PLAYER && playerCategory == PlayerCategory.CONTEXT) {
            return environmentContextPanel.mouseDragged(mouseX, mouseY, button, dragX, dragY);
        }
        if (side == Side.PLAYER && playerCategory == PlayerCategory.REUSE) {
            return reusePanel.mouseDragged(mouseX, mouseY, button, dragX, dragY);
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        updateLayout();
        if (dialogOpen) {
            return true;
        }
        if (delta == 0) {
            return true;
        }
        if (mouseX >= navX && mouseX < navX + navW && mouseY >= navY && mouseY < navY + navH) {
            if (narrow) {
                int steps = (int) Math.signum(delta);
                navScroll += steps * 32;
                navScroll = clampNavScrollForCurrent();
                layoutNav();
                return true;
            }
            if (navMaxScroll > 0) {
                int steps = (int) Math.signum(delta);
                navScroll += steps * 24;
                navScroll = clampNavScrollForCurrent();
                layoutNav();
            }
            return true;
        }
        if (side == Side.PLAYER && playerCategory == PlayerCategory.PROMPTS) {
            GuardedMultiLineEditBox hitBox = null;
            if (promptBoxAreaHit(globalPromptBox, promptGlobalBoxRect, mouseX, mouseY)) {
                hitBox = globalPromptBox;
            } else if (promptBoxAreaHit(maidPromptBox, promptMaidBoxRect, mouseX, mouseY)) {
                hitBox = maidPromptBox;
            }
            if (hitBox != null && hitBox.canScrollDirection(delta)) {
                hitBox.mouseScrolled(mouseX, mouseY, delta);
                return true;
            }
        }
        if (bodyRect.contains(mouseX, mouseY) || mouseInContentArea(mouseX, mouseY)) {
            if (side == Side.SERVER) {
                serverPanel.mouseScrolled(mouseX, mouseY, delta);
                return true;
            }
            if (playerCategory == PlayerCategory.CONTEXT) {
                environmentContextPanel.mouseScrolled(mouseX, mouseY, delta);
                return true;
            }
            if (playerCategory == PlayerCategory.REUSE) {
                reusePanel.mouseScrolled(mouseX, mouseY, delta);
                return true;
            }
            if (playerCategory == PlayerCategory.CHAT) {
                if (chatMaxScroll > 0) {
                    int step = (int) Math.round(delta * SCROLL_STEP);
                    chatScroll = Math.max(0, Math.min(chatMaxScroll, chatScroll - step));
                    layoutChat();
                }
                return true;
            }
            if (playerCategory == PlayerCategory.PROMPTS) {
                if (promptMaxScroll > 0) {
                    int step = (int) Math.round(delta * SCROLL_STEP);
                    promptScroll = Math.max(0, Math.min(promptMaxScroll, promptScroll - step));
                    layoutPrompts();
                }
                return true;
            }
        }
        return mouseInContentArea(mouseX, mouseY) || (mouseX >= frameX && mouseX < frameX + frameW
                && mouseY >= frameY && mouseY < frameY + frameH);
    }

    private int clampNavScrollForCurrent() {
        return Math.max(-navMaxScroll, Math.min(0, navScroll));
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        updateLayout();
        if (dialogOpen) {
            return handleDialogKey(keyCode, scanCode, modifiers);
        }
        boolean shift = (modifiers & GLFW.GLFW_MOD_SHIFT) != 0;
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            if (side == Side.SERVER && (serverBlocked() || serverPanel.isSaveUnconfirmed())) {
                if (serverPanel.isSaveUnconfirmed()) {
                    requestClose();
                }
                return true;
            }
            if (side == Side.PLAYER && playerCategory == PlayerCategory.CONTEXT
                    && environmentContextPanel.handleEscape()) {
                return true;
            }
            if (isPromptFocus(focusedKey)) {
                flushPromptEdits();
            }
            requestClose();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_TAB) {
            if (serverBlocked()) {
                moveFocusByTab(shift);
                return true;
            }
            moveFocusByTab(shift);
            return true;
        }
        if (serverBlocked()) {
            return true;
        }
        if (isPromptFocus(focusedKey)) {
            if (!promptEditable()) {
                return true;
            }
            MultiLineEditBox box = "prompt.global".equals(focusedKey) ? globalPromptBox : maidPromptBox;
            boolean handled = box.keyPressed(keyCode, scanCode, modifiers);
            if (!handled && keyCode == GLFW.GLFW_KEY_ENTER && (modifiers & GLFW.GLFW_MOD_SHIFT) != 0) {
                // 保持原生输入框行为；这里不额外拦截
                return true;
            }
            return true;
        }
        if ("content".equals(focusedKey) && activePanelHasFocus()) {
            boolean handled = activePanelKeyPressed(keyCode, scanCode, modifiers);
            return handled || keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER
                    || keyCode == GLFW.GLFW_KEY_SPACE;
        }
        if (focusedKey != null) {
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER
                    || keyCode == GLFW.GLFW_KEY_SPACE) {
                activateOuter(focusedKey);
                return true;
            }
            return true;
        }
        return false;
    }

    @Override
    public boolean charTyped(char codePoint, int modifiers) {
        updateLayout();
        if (dialogOpen) {
            return true;
        }
        if (serverBlocked()) {
            return true;
        }
        if (isPromptFocus(focusedKey)) {
            if (!promptEditable()) {
                return true;
            }
            MultiLineEditBox box = "prompt.global".equals(focusedKey) ? globalPromptBox : maidPromptBox;
            box.charTyped(codePoint, modifiers);
            return true;
        }
        if ("content".equals(focusedKey) && activePanelHasFocus()) {
            return activePanelCharTyped(codePoint, modifiers);
        }
        return focusedKey != null;
    }

    private void activateOuter(String key) {
        if (key == null) {
            return;
        }
        if (key.equals("tab.player")) {
            handleSideTabClick(Side.PLAYER);
        } else if (key.equals("tab.server")) {
            handleSideTabClick(Side.SERVER);
        } else if (key.equals("close") || key.equals("footer.complete")) {
            requestClose();
        } else if (key.startsWith("nav:")) {
            handleNavClick(key.substring("nav:".length()));
        } else if (key.equals("chat:bubble")) {
            toggleWaitingBubbles();
        } else if (key.startsWith("chat:")) {
            String[] parts = key.split(":");
            if (parts.length >= 3) {
                try {
                    int feature = Integer.parseInt(parts[1]);
                    boolean single = "1".equals(parts[2]);
                    FeatureState st = featureState(feature, single);
                    if (st.enabled()) {
                        toggleFeature(feature, single);
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        } else if (key.equals("prompt.override")) {
            toggleOverride();
        } else if (key.equals("footer.undo")) {
            if (serverPanel.canUndo()) {
                serverPanel.undoChanges();
            }
        } else if (key.equals("footer.apply")) {
            if (serverPanel.canApply()) {
                serverPanel.beginSave(null);
                focusedKey = null;
            }
        } else if (key.equals("content")) {
            if (side == Side.SERVER) {
                serverPanel.activateFocused();
            } else if (playerCategory == PlayerCategory.CONTEXT) {
                environmentContextPanel.activateFocused();
            } else if (playerCategory == PlayerCategory.REUSE) {
                reusePanel.activateFocused();
            }
        }
    }

    private void toggleFeature(int feature, boolean single) {
        if (single) {
            switch (feature) {
                case 0 -> toggleSelfMaid();
                case 1 -> toggleInterMaid();
                case 2 -> toggleSleepMaid();
                default -> toggleToolMaid();
            }
        } else {
            switch (feature) {
                case 0 -> toggleSelfGlobal();
                case 1 -> toggleInterGlobal();
                case 2 -> toggleSleepGlobal();
                default -> toggleToolGlobal();
            }
        }
    }

    // ===== 确认框键盘 =====

    private List<String> dialogFocusKeys() {
        List<String> keys = new ArrayList<>();
        keys.add("dialog.close");
        keys.add("dialog.cancel");
        keys.add("dialog.discard");
        if (serverCanConfirmSave()) {
            keys.add("dialog.yes");
        }
        return keys;
    }

    private void moveDialogFocus(boolean shift) {
        List<String> keys = dialogFocusKeys();
        if (keys.isEmpty()) {
            return;
        }
        int idx = keys.indexOf(dialogFocus);
        int step = shift ? -1 : 1;
        int next;
        if (idx < 0) {
            next = shift ? keys.size() - 1 : 0;
        } else {
            next = (idx + step + keys.size()) % keys.size();
        }
        dialogFocus = keys.get(next);
    }

    private boolean handleDialogKey(int keyCode, int scanCode, int modifiers) {
        boolean shift = (modifiers & GLFW.GLFW_MOD_SHIFT) != 0;
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            cancelDialog();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_TAB) {
            moveDialogFocus(shift);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER
                || keyCode == GLFW.GLFW_KEY_SPACE) {
            if ("dialog.close".equals(dialogFocus) || "dialog.cancel".equals(dialogFocus)) {
                cancelDialog();
            } else if ("dialog.discard".equals(dialogFocus)) {
                dialogDiscard();
            } else if ("dialog.yes".equals(dialogFocus) && serverCanConfirmSave()) {
                dialogConfirmSave();
            }
            return true;
        }
        return true;
    }

    // ===== 渲染 =====

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        updateLayout();
        boolean modal = dialogOpen;
        int effX = modal ? OFFSCREEN : mouseX;
        int effY = modal ? OFFSCREEN : mouseY;

        SetupUi.drawBackdrop(graphics, this.width, this.height);
        drawFrameAndChrome(graphics, effX, effY);
        drawContent(graphics, effX, effY, partialTick, modal);
        renderExternalWidgets(graphics, effX, effY, partialTick);
        if (modal) {
            graphics.fill(0, 0, this.width, this.height, 0xAF080813);
            drawDialog(graphics, mouseX, mouseY);
            renderTooltips(graphics, mouseX, mouseY, true);
            return;
        }
        renderTooltips(graphics, mouseX, mouseY, false);
    }

    private void drawFrameAndChrome(GuiGraphics graphics, int mouseX, int mouseY) {
        SetupUi.drawFrame(graphics, frameX, frameY, frameW, frameH, SetupUi.C_BASE);
        // 头部
        graphics.fill(headerX, headerY, headerX + headerW, headerY + headerH, SetupUi.C_BAR);
        graphics.fill(headerX, headerY + headerH - 2, headerX + headerW, headerY + headerH, SetupUi.C_INK);
        SetupUi.drawAvatar(graphics, headerX + 8, headerY + (headerH - 16) / 2, 1);
        int brandTitleY = headerY + (headerH - 20) / 2;
        graphics.drawString(font, Component.translatable(PREFIX + "title"), headerX + 8 + 16 + 6,
                brandTitleY, SetupUi.C_TEXT, true);
        graphics.drawString(font, brandMaidShown, headerX + 8 + 16 + 6, brandTitleY + 11,
                SetupUi.C_MUTED, true);

        // 页签
        boolean blocked = serverBlocked();
        drawTab(graphics, tabPlayerRect, "tab.player", SetupUi.Icon.PERSON, side == Side.PLAYER, mouseX, mouseY, true);
        drawTab(graphics, tabServerRect, "tab.server", SetupUi.Icon.SERVER, side == Side.SERVER,
                mouseX, mouseY, !blocked);
        boolean closeHover = !blocked && closeRect.contains(mouseX, mouseY);
        SetupUi.drawButton(graphics, font, closeRect.x, closeRect.y, closeRect.w, closeRect.h,
                Component.literal(" "), SetupUi.ButtonStyle.CLOSE, closeHover, "close".equals(focusedKey), !blocked);

        // 主区域底色
        graphics.fill(mainX, mainY, mainX + mainW, mainY + mainH, SetupUi.C_BASE);
        // 导航
        graphics.fill(navX, navY, navX + navW, navY + navH, SetupUi.C_NAV);
        if (narrow) {
            graphics.fill(navX, navY + navH - 2, navX + navW, navY + navH, SetupUi.C_INK);
        } else {
            graphics.fill(navX + navW - 2, navY, navX + navW, navY + navH, SetupUi.C_INK);
            graphics.drawString(font, Component.translatable(PREFIX + "nav.title"),
                    navX + 10, navY + 3, SetupUi.C_MUTED, true);
        }
        Rect navView = navViewport();
        graphics.enableScissor(navView.x, navView.y, navView.x + navView.w, navView.y + navView.h);
        for (NavItem item : navItems) {
            boolean hover = navItemHover(item, mouseX, mouseY);
            boolean focused = ("nav:" + item.key()).equals(focusedKey);
            drawNavItem(graphics, item, hover, focused);
        }
        graphics.disableScissor();

        // 视图标题栏
        drawViewTitle(graphics);

        // 底栏
        graphics.fill(footerX, footerY, footerX + footerW, footerY + footerH, SetupUi.C_FOOT);
        graphics.fill(footerX, footerY, footerX + footerW, footerY + 2, 0xFF151521);
        if (footerStatusIcon != null) {
            SetupUi.drawIcon(graphics, footerStatusIcon, footerStatusX - 10, footerStatusY
                    + (footerLines.size() * font.lineHeight - 8) / 2, 0, false);
        }
        int fy = footerStatusY;
        for (String line : footerLines) {
            graphics.drawString(font, line, footerStatusX, fy, footerStatusColor, true);
            fy += font.lineHeight;
        }
        if (side == Side.PLAYER) {
            boolean hover = footerCompleteRect.contains(mouseX, mouseY);
            SetupUi.drawButton(graphics, font, footerCompleteRect.x, footerCompleteRect.y,
                    footerCompleteRect.w, footerCompleteRect.h,
                    Component.translatable(PREFIX + "done"), SetupUi.ButtonStyle.PRIMARY,
                    hover, "footer.complete".equals(focusedKey), true);
        } else {
            boolean canUndo = serverPanel.canUndo() && !blocked;
            boolean canApply = serverPanel.canApply() && !blocked;
            SetupUi.drawButton(graphics, font, footerUndoRect.x, footerUndoRect.y, footerUndoRect.w, footerUndoRect.h,
                    Component.translatable(PREFIX + "footer.undo"), SetupUi.ButtonStyle.NORMAL,
                    footerUndoRect.contains(mouseX, mouseY), "footer.undo".equals(focusedKey), canUndo);
            SetupUi.drawButton(graphics, font, footerApplyRect.x, footerApplyRect.y, footerApplyRect.w,
                    footerApplyRect.h, Component.translatable(PREFIX + "footer.apply"), SetupUi.ButtonStyle.PRIMARY,
                    footerApplyRect.contains(mouseX, mouseY), "footer.apply".equals(focusedKey), canApply);
        }
    }

    private void drawTab(GuiGraphics graphics, Rect rect, String key, SetupUi.Icon icon, boolean selected,
                         int mouseX, int mouseY, boolean enabled) {
        Component label = Component.translatable(PREFIX + key);
        String text = label.getString();
        boolean hover = enabled && rect.contains(mouseX, mouseY);
        boolean focused = (key).equals(focusedKey);
        SetupUi.drawButton(graphics, font, rect.x, rect.y, rect.w, rect.h, Component.literal(" "),
                selected ? SetupUi.ButtonStyle.PRIMARY : SetupUi.ButtonStyle.NORMAL, hover, focused, enabled);
        int textW = font.width(text);
        int iconW = 8;
        int gap = 4;
        int total = iconW + gap + textW;
        int startX = rect.x + (rect.w - total) / 2;
        int color = !enabled ? SetupUi.C_BTN_DISABLED_TEXT : (selected || hover || focused ? 0xFFFFFFFF : SetupUi.C_TEXT);
        SetupUi.drawIcon(graphics, icon, startX, rect.y + (rect.h - 8) / 2,
                enabled ? 0 : SetupUi.C_BTN_DISABLED_TEXT, false);
        graphics.drawString(font, text, startX + iconW + gap, rect.y + (rect.h - 8) / 2, color, true);
    }

    private void drawNavItem(GuiGraphics graphics, NavItem item, boolean hover, boolean focused) {
        int x = item.rect().x;
        int y = item.rect().y;
        int w = item.rect().w;
        int h = item.rect().h;
        if (item.selected()) {
            graphics.fill(x, y, x + w, y + h, 0xFF343344);
            if (narrow) {
                graphics.fill(x, y + h - 2, x + w, y + h, 0xFFD6BCFF);
            } else {
                graphics.fill(x, y + 2, x + 2, y + h - 2, 0xFFD6BCFF);
            }
        } else if (hover || focused) {
            graphics.fill(x, y, x + w, y + h, 0xFF736B91);
        }
        int textColor = item.selected() ? 0xFFFFFFFF : (hover || focused ? 0xFFFFFFFF : 0xFFD2D0DF);
        int iconX = x + (narrow ? 5 : 8);
        SetupUi.drawIcon(graphics, item.icon(), iconX, y + (h - 8) / 2, 0, false);
        int textX = iconX + 8 + 4;
        String label = SetupUi.ellipsize(font, item.label(), Math.max(10, x + w - textX - 4));
        graphics.drawString(font, label, textX, y + (h - 8) / 2, textColor, true);
    }

    private void drawViewTitle(GuiGraphics graphics) {
        int x = viewX + viewPadX;
        int y = titleY;
        String title = titleLines.isEmpty() ? "" : titleLines.get(0);
        if (subtitleInline && !subtitleLines.isEmpty()) {
            graphics.drawString(font, title, x, y, SetupUi.C_TEXT, true);
            String sub = subtitleLines.get(0);
            graphics.drawString(font, sub, viewX + viewW - viewPadX - font.width(sub), y + (font.lineHeight - 8) / 2,
                    SetupUi.C_MUTED, true);
            y += font.lineHeight;
        } else {
            for (String line : titleLines) {
                graphics.drawString(font, line, x, y, SetupUi.C_TEXT, true);
                y += font.lineHeight;
            }
            if (!subtitleLines.isEmpty()) {
                y += 2;
                for (String line : subtitleLines) {
                    graphics.drawString(font, line, x, y, SetupUi.C_MUTED, true);
                    y += font.lineHeight;
                }
            }
        }
        graphics.fill(viewX + viewPadX, titleBorderY, viewX + viewW - viewPadX, titleBorderY + 1, 0xFF171721);
        graphics.fill(viewX + viewPadX, titleBorderY + 1, viewX + viewW - viewPadX, titleBorderY + 2, 0xFF4F4F60);
    }

    private void drawContent(GuiGraphics graphics, int mouseX, int mouseY, float partialTick, boolean modal) {
        if (side == Side.SERVER) {
            serverPanel.render(graphics, mouseX, mouseY, partialTick, modal);
            return;
        }
        switch (playerCategory) {
            case CHAT -> drawChat(graphics, mouseX, mouseY, modal);
            case PROMPTS -> drawPrompts(graphics, mouseX, mouseY, partialTick, modal);
            case CONTEXT -> environmentContextPanel.render(graphics, mouseX, mouseY, partialTick, modal);
            case REUSE -> reusePanel.render(graphics, mouseX, mouseY, partialTick, modal);
        }
    }

    private void drawChat(GuiGraphics graphics, int mouseX, int mouseY, boolean modal) {
        if (chatBody.w <= 0 || chatBody.h <= 0) {
            return;
        }
        graphics.enableScissor(chatBody.x, chatBody.y, chatBody.x + chatBody.w, chatBody.y + chatBody.h);
        String colFeature = Component.translatable(PREFIX + "chat.col.feature").getString();
        String colAll = Component.translatable(PREFIX + "chat.col.all").getString();
        String colMaid = SetupUi.ellipsize(font, maidName(), chatHeaderMaidRect.w);
        drawCenteredText(graphics, colFeature, chatHeaderLabelRect.x, chatHeaderLabelRect.y,
                chatHeaderLabelRect.w, chatHeaderLabelRect.h, SetupUi.C_MUTED, false);
        drawCenteredText(graphics, colAll, chatHeaderGlobalRect.x, chatHeaderGlobalRect.y,
                chatHeaderGlobalRect.w, chatHeaderGlobalRect.h, SetupUi.C_MUTED, true);
        drawCenteredText(graphics, colMaid, chatHeaderMaidRect.x, chatHeaderMaidRect.y,
                chatHeaderMaidRect.w, chatHeaderMaidRect.h, SetupUi.C_MUTED, true);
        for (int i = 0; i < 4; i++) {
            Rect lr = chatLabelRects[i];
            graphics.fill(lr.x - 2, lr.y + lr.h - 1, lr.x + chatRowW, lr.y + lr.h, 0xFF484858);
            if (lr.y + lr.h < chatBody.y || lr.y > chatBody.y + chatBody.h) {
                continue;
            }
            String name = Component.translatable(PREFIX + "chat.feature." + FEATURE_KEYS[i] + ".name").getString();
            SetupUi.Icon icon = switch (i) {
                case 0 -> SetupUi.Icon.CHAT;
                case 1 -> SetupUi.Icon.PAIR;
                case 2 -> SetupUi.Icon.SLEEP;
                default -> SetupUi.Icon.TOOL;
            };
            int ly = lr.y + (lr.h - font.lineHeight) / 2;
            SetupUi.drawIcon(graphics, icon, lr.x, lr.y + (lr.h - 8) / 2, 0, false);
            String display = SetupUi.ellipsize(font, name, lr.w - 12);
            graphics.drawString(font, display, lr.x + 12, ly, SetupUi.C_TEXT, true);
            boolean labelHover = !modal && lr.contains(mouseX, mouseY);
            if (labelHover) {
                graphics.drawString(font, display, lr.x + 12, ly, SetupUi.C_HI, true);
            }
            drawFeatureButton(graphics, chatGlobalRects[i], i, false, mouseX, mouseY, modal);
            drawFeatureButton(graphics, chatSingleRects[i], i, true, mouseX, mouseY, modal);
        }
        // 本地显示
        graphics.drawString(font, Component.translatable(PREFIX + "chat.local.title").getString(),
                chatLocalTitleRect.x, chatLocalTitleRect.y, SetupUi.C_HI, true);
        int lineX = chatLocalTitleRect.x + font.width(Component.translatable(PREFIX + "chat.local.title").getString()) + 6;
        graphics.fill(lineX, chatLocalTitleRect.y + font.lineHeight / 2,
                chatLocalTitleRect.x + chatRowW, chatLocalTitleRect.y + font.lineHeight / 2 + 1, 0xFF555466);
        boolean bubbleHover = !modal && chatBubbleLabelRect.contains(mouseX, mouseY);
        SetupUi.drawIcon(graphics, SetupUi.Icon.BUBBLE, chatBubbleLabelRect.x,
                chatBubbleLabelRect.y + (chatBubbleLabelRect.h - 8) / 2, 0, false);
        String bubbleText = SetupUi.ellipsize(font,
                Component.translatable(PREFIX + "chat.local.bubble").getString(), chatBubbleLabelRect.w - 12);
        graphics.drawString(font, bubbleText, chatBubbleLabelRect.x + 12,
                chatBubbleLabelRect.y + (chatBubbleLabelRect.h - font.lineHeight) / 2,
                bubbleHover ? SetupUi.C_HI : SetupUi.C_TEXT, true);
        drawToggleStateButton(graphics, chatBubbleRect, waitingBubblesEnabled, false, true,
                chatBubbleRect.contains(mouseX, mouseY) && !modal, "chat:bubble".equals(focusedKey));
        // 说明
        SetupUi.drawWrapped(graphics, font, Component.translatable(PREFIX + "chat.local.note").getString(),
                chatNoteRect.x, chatNoteRect.y, chatNoteRect.w, SetupUi.C_MUTED);
        graphics.disableScissor();
        // 滚动条
        if (chatMaxScroll > 0) {
            drawScrollbar(graphics, chatScrollTrack, chatScrollThumb);
        }
    }

    private void drawFeatureButton(GuiGraphics graphics, Rect r, int feature, boolean single,
                                   int mouseX, int mouseY, boolean modal) {
        FeatureState st = featureState(feature, single);
        boolean hover = !modal && r.contains(mouseX, mouseY);
        boolean focused = ("chat:" + feature + ":" + (single ? "1" : "0")).equals(focusedKey);
        drawToggleStateButton(graphics, r, st.value(), st.locked(), st.enabled(), hover, focused);
    }

    private void drawToggleStateButton(GuiGraphics graphics, Rect r, boolean value, boolean showLock,
                                       boolean enabled, boolean hovered, boolean focused) {
        SetupUi.drawButton(graphics, font, r.x, r.y, r.w, r.h, Component.literal(" "),
                SetupUi.ButtonStyle.TOGGLE, hovered, focused, enabled);
        String text = Component.translatable(PREFIX + (value ? "on" : "off")).getString();
        int textColor = !enabled ? SetupUi.C_BTN_DISABLED_TEXT : (value ? SetupUi.C_GREEN : SetupUi.C_RED);
        int lockW = showLock ? 8 + 3 : 0;
        int textW = font.width(text);
        int start = r.x + (r.w - (textW + lockW)) / 2;
        int y = r.y + (r.h - 8) / 2;
        if (showLock) {
            SetupUi.drawIcon(graphics, SetupUi.Icon.LOCK, start, y,
                    enabled ? SetupUi.C_MUTED : SetupUi.C_BTN_DISABLED_TEXT, false);
        }
        graphics.drawString(font, text, start + lockW, y, textColor, true);
    }

    private void drawCenteredText(GuiGraphics graphics, String text, int x, int y, int w, int h,
                                  int color, boolean center) {
        String shown = SetupUi.ellipsize(font, text, w);
        int tx = center ? x + (w - font.width(shown)) / 2 : x;
        int ty = y + (h - font.lineHeight) / 2;
        graphics.drawString(font, shown, tx, ty, color, true);
    }

    private void drawPrompts(GuiGraphics graphics, int mouseX, int mouseY, float partialTick, boolean modal) {
        graphics.enableScissor(bodyX, bodyY, bodyX + bodyW, bodyY + bodyH);
        boolean editable = promptEditable();
        // 通用提示词
        String globalLabel = Component.translatable(PREFIX + "custom_prompt.global_title").getString();
        if (visible(promptGlobalCaptionRect)) {
            graphics.drawString(font, globalLabel, promptGlobalCaptionRect.x, promptGlobalCaptionRect.y,
                    editable ? SetupUi.C_TEXT : SetupUi.C_MUTED, true);
        }
        if (visible(promptGlobalBoxRect)) {
            drawPromptBox(graphics, globalPromptBox, promptGlobalBoxRect, mouseX, mouseY, modal, editable);
        }
        String maidLabel = Component.translatable(PREFIX + "custom_prompt.maid_title", maidName()).getString();
        if (visible(promptMaidCaptionRect)) {
            graphics.drawString(font, maidLabel, promptMaidCaptionRect.x, promptMaidCaptionRect.y,
                    editable ? SetupUi.C_TEXT : SetupUi.C_MUTED, true);
        }
        if (visible(promptMaidBoxRect)) {
            drawPromptBox(graphics, maidPromptBox, promptMaidBoxRect, mouseX, mouseY, modal, editable);
        }
        if (visible(promptOverrideRect)) {
            boolean hover = !modal && promptOverrideRect.contains(mouseX, mouseY);
            SetupUi.drawButton(graphics, font, promptOverrideRect.x, promptOverrideRect.y,
                    promptOverrideRect.w, promptOverrideRect.h,
                    Component.translatable(PREFIX + "custom_prompt.override",
                            Component.translatable(PREFIX + (overrideEnabled ? "on" : "off"))),
                    SetupUi.ButtonStyle.NORMAL, hover, "prompt.override".equals(focusedKey), editable);
        }
        String hint = overrideHintText();
        if (!hint.isEmpty() && !promptHintRect.equals(Rect.EMPTY)) {
            SetupUi.drawWrapped(graphics, font, hint, promptHintRect.x, promptHintRect.y, promptHintRect.w,
                    SetupUi.C_GOLD);
        }
        graphics.disableScissor();
        if (promptMaxScroll > 0) {
            drawScrollbar(graphics, promptScrollTrack, promptScrollThumb);
        }
    }

    private void drawPromptBox(GuiGraphics graphics, GuardedMultiLineEditBox box, Rect r,
                               int mouseX, int mouseY, boolean modal, boolean editable) {
        box.setEditable(editable);
        int effX = editable && !modal ? mouseX : OFFSCREEN;
        int effY = editable && !modal ? mouseY : OFFSCREEN;
        box.render(graphics, effX, effY, 0.0F);
    }

    private boolean visible(Rect r) {
        return r.y + r.h > bodyY && r.y < bodyY + bodyH;
    }

    private void drawScrollbar(GuiGraphics graphics, Rect track, Rect thumb) {
        graphics.fill(track.x, track.y, track.x + track.w, track.y + track.h, 0xFF191921);
        if (thumb.w > 0 && thumb.h > 0) {
            graphics.fill(thumb.x, thumb.y, thumb.x + thumb.w, thumb.y + thumb.h, 0xFF878699);
        }
    }

    private void drawDialog(GuiGraphics graphics, int mouseX, int mouseY) {
        int x = dialogRect.x;
        int y = dialogRect.y;
        int w = dialogRect.w;
        int h = dialogRect.h;
        int headerH = 26;
        SetupUi.drawFrame(graphics, x, y, w, h, SetupUi.C_BASE);
        graphics.fill(x + 2, y + 2, x + w - 2, y + headerH, SetupUi.C_BAR);
        graphics.fill(x + 2, y + headerH, x + w - 2, y + headerH + 1, SetupUi.C_INK);
        graphics.drawString(font, Component.translatable(PREFIX + "dialog.title"), x + 10, y + (headerH - 8) / 2,
                SetupUi.C_TEXT, true);
        boolean closeHover = dialogCloseRect.contains(mouseX, mouseY);
        SetupUi.drawButton(graphics, font, dialogCloseRect.x, dialogCloseRect.y, dialogCloseRect.w, dialogCloseRect.h,
                Component.literal(" "), SetupUi.ButtonStyle.CLOSE, closeHover, "dialog.close".equals(dialogFocus), true);
        int my = y + headerH + 10;
        for (String line : dialogMessageLines) {
            graphics.drawString(font, line, x + 10, my, SetupUi.C_TEXT, true);
            my += font.lineHeight;
        }
        SetupUi.drawButton(graphics, font, dialogCancelRect.x, dialogCancelRect.y, dialogCancelRect.w,
                dialogCancelRect.h, Component.translatable(PREFIX + "dialog.cancel"), SetupUi.ButtonStyle.NORMAL,
                dialogCancelRect.contains(mouseX, mouseY), "dialog.cancel".equals(dialogFocus), true);
        SetupUi.drawButton(graphics, font, dialogDiscardRect.x, dialogDiscardRect.y, dialogDiscardRect.w,
                dialogDiscardRect.h, Component.translatable(PREFIX + "dialog.discard"), SetupUi.ButtonStyle.NORMAL,
                dialogDiscardRect.contains(mouseX, mouseY), "dialog.discard".equals(dialogFocus), true);
        SetupUi.drawButton(graphics, font, dialogYesRect.x, dialogYesRect.y, dialogYesRect.w, dialogYesRect.h,
                Component.translatable(PREFIX + (dialogExternal ? "dialog.yes_save" : "dialog.yes_save_leave")),
                SetupUi.ButtonStyle.PRIMARY, dialogYesRect.contains(mouseX, mouseY),
                "dialog.yes".equals(dialogFocus), serverCanConfirmSave());
    }

    private void renderExternalWidgets(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        for (GuiEventListener listener : this.children()) {
            if (listener instanceof Renderable renderable) {
                renderable.render(graphics, mouseX, mouseY, partialTick);
            }
        }
    }

    // ===== 浮层提示 =====

    private boolean isExternalArea(double mouseX, double mouseY) {
        return mouseX >= 4 && mouseX < 50 && mouseY >= 2 && mouseY < 26;
    }

    private void renderTooltips(GuiGraphics graphics, int mouseX, int mouseY, boolean modal) {
        int centerX = mouseX;
        int centerY = mouseY;
        if (modal) {
            if (dialogOpen) {
                if (dialogYesRect.contains(mouseX, mouseY) && !serverCanConfirmSave()) {
                    showTooltip(graphics, mouseX, mouseY, List.of(Component.translatable(PREFIX + "dialog.yes_lock")));
                }
            }
            return;
        }
        if (isExternalArea(mouseX, mouseY)) {
            return;
        }
        // 内容区域优先
        if (bodyRect.contains(mouseX, mouseY) || mouseInContentArea(mouseX, mouseY)) {
            if (side == Side.SERVER) {
                serverPanel.renderTooltip(graphics, mouseX, mouseY, width, height, false);
                return;
            }
            if (playerCategory == PlayerCategory.CONTEXT) {
                if (environmentContextPanel.renderTooltip(graphics, mouseX, mouseY, width, height, false)) {
                    return;
                }
            } else if (playerCategory == PlayerCategory.REUSE) {
                reusePanel.renderTooltip(graphics, mouseX, mouseY, width, height, false);
                return;
            } else if (playerCategory == PlayerCategory.CHAT) {
                if (renderChatTooltip(graphics, mouseX, mouseY)) {
                    return;
                }
            } else if (playerCategory == PlayerCategory.PROMPTS) {
                if (renderPromptTooltip(graphics, mouseX, mouseY)) {
                    return;
                }
            }
        }
        // 头部
        if (tabPlayerRect.contains(mouseX, mouseY)) {
            showTooltip(graphics, mouseX, mouseY, tooltipLines(PREFIX + "tab.player.tooltip"));
            return;
        }
        if (tabServerRect.contains(mouseX, mouseY)) {
            showTooltip(graphics, mouseX, mouseY, tooltipLines(PREFIX + "tab.server.tooltip"));
            return;
        }
        if (closeRect.contains(mouseX, mouseY)) {
            showTooltip(graphics, mouseX, mouseY, tooltipLines(PREFIX + "close.tooltip"));
            return;
        }
        if (brandMaidTruncated && brandMaidRect.contains(mouseX, mouseY)) {
            showTooltip(graphics, mouseX, mouseY, List.of(Component.literal(brandMaidFull)));
            return;
        }
        // 导航
        for (NavItem item : navItems) {
            if (navItemHover(item, mouseX, mouseY)) {
                if (side == Side.PLAYER) {
                    showTooltip(graphics, mouseX, mouseY, tooltipLines(item.tooltip()));
                } else if (font.width(item.label()) > item.rect().w - 20) {
                    showTooltip(graphics, mouseX, mouseY, List.of(Component.literal(item.label())));
                }
                return;
            }
        }
        // 底栏
        if (side == Side.PLAYER) {
            if (footerCompleteRect.contains(mouseX, mouseY)) {
                showTooltip(graphics, mouseX, mouseY, tooltipLines(PREFIX + "done.tooltip"));
                return;
            }
        } else {
            if (footerUndoRect.contains(mouseX, mouseY)) {
                showTooltip(graphics, mouseX, mouseY, tooltipLines(PREFIX + "footer.undo.tooltip"));
                return;
            }
            if (footerApplyRect.contains(mouseX, mouseY)) {
                showTooltip(graphics, mouseX, mouseY, tooltipLines(PREFIX + "footer.apply.tooltip"));
                return;
            }
        }
        if (footerHint != null && footerStatusIcon != null && mouseY >= footerY && mouseY < footerY + footerH
                && mouseX < footerX + footerW - (side == Side.PLAYER ? footerCompleteRect.w + 16 : 150)
                && isFooterTextTruncated()) {
            showTooltip(graphics, mouseX, mouseY, List.of(Component.literal(footerStatusText)));
        }
    }

    private boolean isFooterTextTruncated() {
        return footerLines.size() * font.lineHeight > footerH - 8;
    }

    private boolean renderChatTooltip(GuiGraphics graphics, int mouseX, int mouseY) {
        for (int i = 0; i < 4; i++) {
            if (chatGlobalRects[i].contains(mouseX, mouseY)) {
                FeatureState st = featureState(i, false);
                if (st.locked() && st.reason() != null) {
                    showTooltip(graphics, mouseX, mouseY, List.of(Component.literal(st.reason())));
                } else {
                    showTooltip(graphics, mouseX, mouseY, tooltipLines(PREFIX + "chat.feature."
                            + FEATURE_KEYS[i] + ".global_tooltip", st.helpArgs()));
                }
                return true;
            }
            if (chatSingleRects[i].contains(mouseX, mouseY)) {
                FeatureState st = featureState(i, true);
                if (st.locked() && st.reason() != null) {
                    showTooltip(graphics, mouseX, mouseY, List.of(Component.literal(st.reason())));
                } else {
                    showTooltip(graphics, mouseX, mouseY, tooltipLines(PREFIX + "chat.feature."
                            + FEATURE_KEYS[i] + ".single_tooltip", maidName()));
                }
                return true;
            }
            if (chatLabelRects[i].contains(mouseX, mouseY)) {
                String key = PREFIX + (i == 3 ? "chat.feature.tool.global_tooltip" : "chat.feature."
                        + FEATURE_KEYS[i] + ".label_tooltip");
                showTooltip(graphics, mouseX, mouseY, tooltipLines(key));
                return true;
            }
        }
        if (chatBubbleRect.contains(mouseX, mouseY) || chatBubbleLabelRect.contains(mouseX, mouseY)) {
            showTooltip(graphics, mouseX, mouseY, tooltipLines(PREFIX + "chat.local.bubble.tooltip"));
            return true;
        }
        return false;
    }

    private boolean renderPromptTooltip(GuiGraphics graphics, int mouseX, int mouseY) {
        boolean inBody = bodyRect.contains(mouseX, mouseY);
        boolean overGlobal = promptBoxAreaHit(globalPromptBox, promptGlobalBoxRect, mouseX, mouseY)
                || (inBody && promptGlobalCaptionRect.contains(mouseX, mouseY));
        boolean overMaid = promptBoxAreaHit(maidPromptBox, promptMaidBoxRect, mouseX, mouseY)
                || (inBody && promptMaidCaptionRect.contains(mouseX, mouseY));
        if ((overGlobal || overMaid) && !promptEditable()) {
            String reason = !promptLoaded
                    ? Component.translatable(PREFIX + "hint.loading").getString()
                    : Component.translatable(PREFIX + "reuse.locked_warning").getString();
            showTooltip(graphics, mouseX, mouseY, List.of(Component.literal(reason)));
            return true;
        }
        if (promptOverrideRect.contains(mouseX, mouseY)) {
            if (!promptEditable()) {
                String reason = !promptLoaded
                        ? Component.translatable(PREFIX + "hint.loading").getString()
                        : Component.translatable(PREFIX + "reuse.locked_warning").getString();
                showTooltip(graphics, mouseX, mouseY, List.of(Component.literal(reason)));
            } else {
                showTooltip(graphics, mouseX, mouseY,
                        tooltipLines(PREFIX + "custom_prompt.override.tooltip", maidName()));
            }
            return true;
        }
        return false;
    }

    private void showTooltip(GuiGraphics graphics, int mouseX, int mouseY, List<Component> lines) {
        SetupUi.renderTooltip(graphics, font, lines, width, height, mouseX, mouseY);
    }

    private List<Component> tooltipLines(String key, Object... args) {
        String raw = Component.translatable(key, args).getString();
        return splitTooltip(raw);
    }

    private static List<Component> splitTooltip(String raw) {
        List<Component> lines = new ArrayList<>();
        if (raw == null || raw.isEmpty()) {
            return lines;
        }
        String[] pipe = raw.split("\\|", 2);
        addTooltipParagraph(lines, pipe[0], false);
        if (pipe.length > 1) {
            addTooltipParagraph(lines, pipe[1], true);
        }
        return lines;
    }

    private static void addTooltipParagraph(List<Component> out, String text, boolean gold) {
        String[] paras = text.split("\n", -1);
        for (String para : paras) {
            if (para.isEmpty()) {
                continue;
            }
            Component c = Component.literal(para);
            if (gold) {
                c = c.copy().withStyle(ChatFormatting.GOLD);
            }
            out.add(c);
        }
    }

    // ===== 可整体禁用编辑的多行输入框 =====

    private static class GuardedMultiLineEditBox extends MultiLineEditBox {

        private boolean editable = true;

        private GuardedMultiLineEditBox(Font font, int x, int y, int width, int height, Component placeholder) {
            super(font, x, y, width, height, placeholder, Component.empty());
        }

        private void setEditable(boolean editable) {
            this.editable = editable;
            if (!editable) {
                setFocused(false);
            }
        }

        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            return this.editable && super.mouseClicked(mouseX, mouseY, button);
        }

        @Override
        public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
            return this.editable && super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
        }

        @Override
        public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
            return this.editable && super.keyPressed(keyCode, scanCode, modifiers);
        }

        @Override
        public boolean charTyped(char codePoint, int modifiers) {
            return this.editable && super.charTyped(codePoint, modifiers);
        }

        boolean isScrollbarShown() {
            return scrollbarVisible();
        }

        double getScrollAmountInternal() {
            return scrollAmount();
        }

        void setScrollAmountInternal(double amount) {
            setScrollAmount(Math.min(amount, getMaxScrollAmount()));
        }

        /** 按滚轮方向判断内部是否还能继续滚动 */
        boolean canScrollDirection(double delta) {
            if (delta > 0.0D) {
                return scrollAmount() > 0.0D;
            }
            if (delta < 0.0D) {
                return scrollAmount() < (double) getMaxScrollAmount();
            }
            return false;
        }

        /** 解除原版滚动条拖动的内部状态 */
        void stopScrolling() {
            super.mouseReleased(getX(), getY(), 0);
        }
    }
}
