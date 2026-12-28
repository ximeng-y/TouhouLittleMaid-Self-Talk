package com.maidmod.selftalk.client;

import com.maidmod.selftalk.EnvironmentContextMode;
import com.maidmod.selftalk.EnvironmentContextOption;
import com.maidmod.selftalk.EnvironmentContextSettings;
import com.maidmod.selftalk.HistoryContextMode;
import com.maidmod.selftalk.network.EnvironmentContextConfigRequestMessage;
import com.maidmod.selftalk.network.EnvironmentContextConfigResponseMessage;
import com.maidmod.selftalk.network.EnvironmentContextConfigSetMessage;
import com.maidmod.selftalk.network.EnvironmentContextNaturalLanguageSetMessage;
import com.maidmod.selftalk.network.HistoryContextModeSetMessage;
import com.maidmod.selftalk.network.SelfTalkPackets;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 玩家设置 →「聊天上下文」分类的嵌入式面板。
 * <p>
 * 会话与同步规则沿用旧环境上下文浮层：每次从关闭状态打开换新 sessionId 并立即请求快照，
 * Request/Set 共用递增 seq，只接受仍打开、会话匹配、最新 seq 的完整回包；
 * 无待确认时每 40 tick 查询，Set 超时改新序号查询（不重发 Set），Request 超时同序号重查。
 * <p>
 * 预制回复页可能复用本面板的已确认历史模式，但不会渲染或接收本面板输入；
 * 会话开启与页面可见由 Screen 分开调度。
 */
@OnlyIn(Dist.CLIENT)
public final class EnvironmentContextPanel {

    private static final int POLL_TICKS = 40;
    private static final int SET_CONFIRM_TIMEOUT_TICKS = 40;

    private static final int HEADER_ROW_HEIGHT = 26;
    private static final int SEARCH_ROW_HEIGHT = 26;
    private static final int ROW_HEIGHT = 26;
    private static final int BUTTON_HEIGHT = 20;
    private static final int SCROLL_ROWS_PER_NOTCH = 3;
    private static final int TRACK_WIDTH = 6;
    private static final int MIN_THUMB_HEIGHT = 16;

    private final Font font;

    // ===== 会话与同步状态 =====
    private boolean sessionOpen;
    private UUID sessionId;
    private long seq;
    private long latestIssuedSeq;
    private boolean awaitingResponse;
    private boolean pendingSet;
    private int ticksSinceIssue;
    private boolean hasSnapshot;
    private boolean adminEnabled = true;
    /** 已存偏好（非管理员门控后的有效值） */
    private final Map<String, EnvironmentContextMode> modes = new LinkedHashMap<>();
    private final Map<String, EnvironmentContextSettings.Availability> availability = new LinkedHashMap<>();
    private boolean naturalLanguageEnabled;
    private HistoryContextMode historyMode = HistoryContextMode.FULL;
    /** 最近一次服务端快照确认的历史模式（预回复页面只读这个值） */
    private HistoryContextMode confirmedHistoryMode = HistoryContextMode.FULL;
    private boolean historyChangePending;

    // ===== 搜索与过滤 =====
    private final SettingsInputBox searchBox;
    private String query = "";
    private boolean suppressSearchEdit;
    private final List<EnvironmentContextOption> filteredOptions = new ArrayList<>();

    // ===== 布局 =====
    private int viewX;
    private int viewY;
    private int viewW;
    private int viewH;
    private int rowX;
    private int rowW;
    private int scrollReserve = 12;
    private int buttonW;
    private int buttonX;
    private int listTop;
    private int listBottom;
    private int viewportHeight;
    private int contentHeight;
    private int maxScroll;
    private int scrollOffset;
    private int trackX;
    private int footerTop;
    private int footerHeight;
    private List<String> footerLines = List.of();
    /** 矮屏时固定头部/底部放不下列表，改为整页滚动并为列表保留完整高度 */
    private boolean stackedScroll;
    private int panelScroll;
    private int panelMaxScroll;
    private int panelContentHeight;

    // ===== 交互 =====
    private String focusedKey;
    private boolean draggingThumb;
    private int dragGrabOffset;
    private int draggingThumbGrab;

    public EnvironmentContextPanel(Font font) {
        this.font = font;
        for (EnvironmentContextOption option : EnvironmentContextOption.ALL) {
            modes.put(option.key(), option.defaultMode());
            availability.put(option.key(), EnvironmentContextSettings.Availability.PROVIDER_MISSING);
        }
        this.searchBox = new SettingsInputBox(font);
        this.searchBox.setBordered(false);
        this.searchBox.setMaxLength(128);
        this.searchBox.setHint(Component.translatable(
                "config.maid_self_talk.screen.player_settings.context.search.placeholder"));
        this.searchBox.setTextColor(0xFFFFFFFF);
        this.searchBox.setResponder(text -> {
            if (suppressSearchEdit) {
                return;
            }
            query = text;
            applyFilter();
            scrollOffset = 0;
            panelScroll = 0;
        });
        applyFilter();
    }

    // ===== 会话入口 =====

    boolean isSessionOpen() {
        return sessionOpen;
    }

    /** 打开会话：换新 sessionId，清掉上次乐观值，立即请求快照 */
    void open() {
        this.sessionOpen = true;
        this.sessionId = UUID.randomUUID();
        this.seq = 0;
        this.latestIssuedSeq = 0;
        this.awaitingResponse = false;
        this.pendingSet = false;
        this.ticksSinceIssue = 0;
        this.hasSnapshot = false;
        this.adminEnabled = true;
        this.naturalLanguageEnabled = false;
        this.historyMode = HistoryContextMode.FULL;
        this.confirmedHistoryMode = HistoryContextMode.FULL;
        this.historyChangePending = false;
        this.scrollOffset = 0;
        this.panelScroll = 0;
        this.draggingThumb = false;
        this.focusedKey = null;
        this.searchBox.setFocused(false);
        clearSearch();
        for (EnvironmentContextOption option : EnvironmentContextOption.ALL) {
            modes.put(option.key(), option.defaultMode());
            availability.put(option.key(), EnvironmentContextSettings.Availability.PROVIDER_MISSING);
        }
        applyFilter();
        sendRequest(true);
    }

    /** 关闭会话：停止请求与周期查询；之后回包一概忽略，已发出的 Set 不撤销 */
    void close() {
        this.sessionOpen = false;
        this.awaitingResponse = false;
        this.pendingSet = false;
        this.draggingThumb = false;
        clearFocus();
    }

    /** 切出「聊天上下文」分类时清空搜索；会话仍保留（供预制回复页读取历史模式） */
    void clearSearch() {
        this.query = "";
        suppressSearchEdit = true;
        if (!searchBox.getValue().isEmpty()) {
            searchBox.setValue("");
        }
        suppressSearchEdit = false;
        applyFilter();
        scrollOffset = 0;
        panelScroll = 0;
    }

    /** 重新进入上下文页（保留会话）：回到顶部并清除焦点，不改变选项与待确认状态 */
    void resetViewForReentry() {
        this.scrollOffset = 0;
        this.panelScroll = 0;
        this.draggingThumb = false;
        clearFocus();
    }

    private void applyFilter() {
        filteredOptions.clear();
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        for (EnvironmentContextOption option : EnvironmentContextOption.ALL) {
            String name = Component.translatable(nameKey(option)).getString().toLowerCase(Locale.ROOT);
            if (needle.isEmpty() || name.contains(needle)) {
                filteredOptions.add(option);
            }
        }
    }

    // ===== 网络测试接口 =====

    private void sendRequest(boolean newSeq) {
        if (newSeq) {
            seq++;
            latestIssuedSeq = seq;
        }
        awaitingResponse = true;
        pendingSet = false;
        ticksSinceIssue = 0;
        if (sessionId != null) {
            SelfTalkPackets.CHANNEL.sendToServer(new EnvironmentContextConfigRequestMessage(sessionId, latestIssuedSeq));
        }
    }

    private long nextSeq() {
        seq++;
        latestIssuedSeq = seq;
        awaitingResponse = true;
        pendingSet = true;
        ticksSinceIssue = 0;
        return latestIssuedSeq;
    }

    private void toggleNaturalLanguage() {
        if (!toggleConfigurable() || Minecraft.getInstance().getConnection() == null) {
            return;
        }
        boolean next = !naturalLanguageEnabled;
        naturalLanguageEnabled = next;
        long s = nextSeq();
        SelfTalkPackets.CHANNEL.sendToServer(new EnvironmentContextNaturalLanguageSetMessage(sessionId, s, next));
    }

    private void cycleHistoryMode() {
        if (!toggleConfigurable() || Minecraft.getInstance().getConnection() == null) {
            return;
        }
        HistoryContextMode next = historyMode.next();
        historyMode = next;
        historyChangePending = true;
        long s = nextSeq();
        SelfTalkPackets.CHANNEL.sendToServer(new HistoryContextModeSetMessage(sessionId, s, next.id()));
    }

    private void cycleModeUnchecked(EnvironmentContextOption option) {
        String key = option.key();
        if (!rowConfigurable(option) || Minecraft.getInstance().getConnection() == null) {
            return;
        }
        EnvironmentContextMode next = modes.getOrDefault(key, option.defaultMode()).next();
        modes.put(key, next);
        long s = nextSeq();
        SelfTalkPackets.CHANNEL.sendToServer(
                new EnvironmentContextConfigSetMessage(sessionId, s, key, next.id()));
    }

    /** 客户端每 tick 驱动：轮询、待确认操作的超时与重查（会话开启即驱动，不要求页面可见） */
    void tick() {
        if (!sessionOpen) {
            return;
        }
        searchBox.tick();
        ticksSinceIssue++;
        if (awaitingResponse) {
            if (pendingSet) {
                if (ticksSinceIssue > SET_CONFIRM_TIMEOUT_TICKS) {
                    sendRequest(true);
                }
            } else if (ticksSinceIssue >= SET_CONFIRM_TIMEOUT_TICKS) {
                sendRequest(false);
            }
            return;
        }
        if (ticksSinceIssue >= POLL_TICKS) {
            sendRequest(true);
        }
    }

    /** 应用权威快照：只接受打开 + 会话匹配 + 最新 seq + 完整形状 */
    void applyResponse(EnvironmentContextConfigResponseMessage payload) {
        if (!sessionOpen || sessionId == null || !sessionId.equals(payload.getSessionId())) {
            return;
        }
        if (payload.getSeq() != latestIssuedSeq || !payload.isValidShape()) {
            return;
        }
        for (EnvironmentContextConfigResponseMessage.Row row : payload.getRows()) {
            EnvironmentContextMode mode = EnvironmentContextMode.fromId(row.modeId());
            if (mode != null) {
                modes.put(row.contextKey(), mode);
            }
            availability.put(row.contextKey(), EnvironmentContextSettings.Availability.fromId(row.availability()));
        }
        adminEnabled = payload.isAdminEnabled();
        naturalLanguageEnabled = payload.isNaturalLanguageEnabled();
        HistoryContextMode parsed = HistoryContextMode.fromId(payload.getHistoryContextModeId());
        historyMode = parsed == null ? HistoryContextMode.FULL : parsed;
        confirmedHistoryMode = historyMode;
        historyChangePending = false;
        hasSnapshot = true;
        awaitingResponse = false;
        pendingSet = false;
        ticksSinceIssue = 0;
    }

    // ===== 预制回复页读取已确认历史模式 =====

    boolean isHistoryConfirmedFull() {
        return sessionOpen && hasSnapshot && confirmedHistoryMode == HistoryContextMode.FULL
                && !historyChangePending && historyMode == confirmedHistoryMode;
    }

    HistoryContextMode confirmedHistoryMode() {
        return confirmedHistoryMode;
    }

    // ===== 状态判定 =====

    private boolean rowConfigurable(EnvironmentContextOption option) {
        return hasSnapshot && adminEnabled
                && availability.get(option.key()) == EnvironmentContextSettings.Availability.AVAILABLE;
    }

    private boolean toggleConfigurable() {
        return hasSnapshot && adminEnabled;
    }

    private String disabledReasonKey(EnvironmentContextOption option) {
        if (!hasSnapshot) {
            return "config.maid_self_talk.screen.player_settings.context.loading";
        }
        if (!adminEnabled) {
            return "config.maid_self_talk.screen.player_settings.context.disabled.admin";
        }
        return switch (availability.get(option.key())) {
            case AVAILABLE -> null;
            case EVENT_MASTER_DISABLED -> "config.maid_self_talk.screen.player_settings.context.disabled.event_master";
            case HURT_DISABLED -> "config.maid_self_talk.screen.player_settings.context.disabled.hurt";
            case SELF_DISABLED -> "config.maid_self_talk.screen.player_settings.context.disabled.self";
            case IDENTITY_NOT_REGISTERED -> "config.maid_self_talk.screen.player_settings.context.disabled.identity";
            case PROVIDER_MISSING -> "config.maid_self_talk.screen.player_settings.context.disabled.provider";
            case CURIOS_NOT_LOADED -> "config.maid_self_talk.screen.player_settings.context.disabled.curios_missing";
            case MAID_CURIOS_DISABLED ->
                    "config.maid_self_talk.screen.player_settings.context.disabled.maid_curios_disabled";
        };
    }

    private String toggleReasonKey() {
        if (!hasSnapshot) {
            return "config.maid_self_talk.screen.player_settings.context.loading";
        }
        if (!adminEnabled) {
            return "config.maid_self_talk.screen.player_settings.context.disabled.admin";
        }
        return null;
    }

    private static String nameKey(EnvironmentContextOption option) {
        return EnvironmentContextSettings.nameKey(option);
    }

    private static String modeKey(EnvironmentContextMode mode) {
        return "config.maid_self_talk.screen.player_settings.context.mode." + mode.id();
    }

    private static String historyModeKey(HistoryContextMode mode) {
        return "config.maid_self_talk.screen.player_settings.context.history.mode." + mode.id();
    }

    private static String rowDescriptionKey(EnvironmentContextOption option) {
        return switch (option.key()) {
            case EnvironmentContextOption.KEY_IDENTITY ->
                    "config.maid_self_talk.screen.player_settings.context.row.nearby_maid_identities";
            case EnvironmentContextOption.KEY_DEATHS ->
                    "config.maid_self_talk.screen.player_settings.context.row.recent_deaths";
            case EnvironmentContextOption.KEY_PLAYER_HURT ->
                    "config.maid_self_talk.screen.player_settings.context.row.recent_player_hurt";
            case EnvironmentContextOption.KEY_SELF_HURT ->
                    "config.maid_self_talk.screen.player_settings.context.row.recent_self_hurt";
            case EnvironmentContextOption.KEY_SELF_REVIVE ->
                    "config.maid_self_talk.screen.player_settings.context.row.recent_self_revive";
            case EnvironmentContextOption.KEY_SELF_KILLS ->
                    "config.maid_self_talk.screen.player_settings.context.row.recent_self_kills";
            case EnvironmentContextOption.KEY_MAID_BAUBLES ->
                    "config.maid_self_talk.screen.player_settings.context.row.maid_baubles";
            case EnvironmentContextOption.KEY_MAID_CURIOS ->
                    "config.maid_self_talk.screen.player_settings.context.row.maid_curios";
            case EnvironmentContextOption.KEY_USER_CURIOS ->
                    "config.maid_self_talk.screen.player_settings.context.row.user_curios";
            default -> null;
        };
    }

    // ===== 布局 =====

    void layout(int x, int y, int width, int height) {
        this.viewX = x;
        this.viewY = y;
        this.viewW = Math.max(120, width);
        this.viewH = Math.max(80, height);
        this.trackX = x + viewW - 8;
        this.rowX = x + 2;
        this.rowW = Math.max(80, trackX - 4 - rowX);
        this.buttonW = Math.max(84, Math.min(150, (int) Math.round(rowW * 0.33)));
        this.buttonX = rowX + rowW - buttonW;

        int headerH = HEADER_ROW_HEIGHT * 2 + SEARCH_ROW_HEIGHT;
        // 底栏帮助文本（按实际宽度换行）
        String footerText = footerText();
        footerLines = SetupUi.wrapText(font, footerText, rowW);
        footerHeight = footerLines.size() * font.lineHeight + 6;
        this.contentHeight = filteredOptions.size() * ROW_HEIGHT;
        // 固定头部、底栏后至少保留两行完整条目，否则改为整页滚动
        int normalListHeight = viewH - (headerH + 2) - (footerHeight + 4);
        this.stackedScroll = normalListHeight < ROW_HEIGHT * 2;
        if (stackedScroll) {
            int listHeight = Math.max(contentHeight, ROW_HEIGHT);
            this.viewportHeight = listHeight;
            this.maxScroll = 0;
            this.scrollOffset = 0;
            int docListTop = headerH + 2;
            this.panelContentHeight = docListTop + listHeight + 3 + footerHeight;
            this.panelMaxScroll = Math.max(0, panelContentHeight - viewH);
            this.panelScroll = Math.max(0, Math.min(panelMaxScroll, panelScroll));
            this.listTop = viewY + docListTop - panelScroll;
            this.listBottom = listTop + listHeight;
            this.footerTop = listBottom + 3;
        } else {
            this.stackedScroll = false;
            this.panelScroll = 0;
            this.panelMaxScroll = 0;
            this.panelContentHeight = 0;
            this.footerTop = viewY + viewH - footerHeight;
            this.listTop = viewY + headerH + 2;
            this.listBottom = footerTop - 4;
            this.viewportHeight = Math.max(0, listBottom - listTop);
            this.maxScroll = Math.max(0, contentHeight - viewportHeight);
            this.scrollOffset = clampScroll(scrollOffset);
        }

        placeSearchBox();
        searchBox.setVisible(true);
    }

    /** 搜索框外框顶端为 searchBoxY()+3，文字垂直居中，命中区覆盖整个 20 像素框高 */
    private void placeSearchBox() {
        int top = searchBoxY() + 3;
        searchBox.setX(rowX + 3);
        searchBox.setY(top + (20 - font.lineHeight) / 2);
        searchBox.setWidth(Math.max(20, rowW - 6));
        searchBox.setHitBounds(top, 20);
    }

    private int clampPanelScroll(int value) {
        return Math.max(0, Math.min(panelMaxScroll, value));
    }

    private String footerText() {
        if (!hasSnapshot) {
            return Component.translatable("config.maid_self_talk.screen.player_settings.context.loading").getString();
        }
        if (!adminEnabled) {
            return Component.translatable("config.maid_self_talk.screen.player_settings.context.disabled.admin")
                    .getString();
        }
        return Component.translatable("config.maid_self_talk.screen.player_settings.context.footer").getString();
    }

    private int clampScroll(int value) {
        return Math.max(0, Math.min(value, maxScroll));
    }

    private int rowScreenY(int index) {
        return listTop + index * ROW_HEIGHT - scrollOffset;
    }

    private boolean rowVisible(int index) {
        int y = rowScreenY(index);
        return y + ROW_HEIGHT > listTop && y < listBottom;
    }

    private int thumbHeight() {
        if (stackedScroll) {
            if (panelMaxScroll <= 0 || panelContentHeight <= 0) {
                return viewH;
            }
            return Math.min(viewH, Math.max(MIN_THUMB_HEIGHT, viewH * viewH / panelContentHeight));
        }
        if (maxScroll <= 0 || contentHeight <= 0) {
            return viewportHeight;
        }
        return Math.max(MIN_THUMB_HEIGHT, viewportHeight * viewportHeight / contentHeight);
    }

    private int thumbY() {
        if (stackedScroll) {
            int range = viewH - thumbHeight();
            if (panelMaxScroll <= 0 || range <= 0) {
                return viewY;
            }
            return viewY + panelScroll * range / panelMaxScroll;
        }
        int range = viewportHeight - thumbHeight();
        if (maxScroll <= 0 || range <= 0) {
            return listTop;
        }
        return listTop + scrollOffset * range / maxScroll;
    }

    private int trackTop() {
        return stackedScroll ? viewY : listTop;
    }

    private int trackBottom() {
        return stackedScroll ? viewY + viewH : listBottom;
    }

    private int naturalY() {
        return viewY - panelScroll;
    }

    private int historyY() {
        return viewY + HEADER_ROW_HEIGHT - panelScroll;
    }

    private int nameWidth() {
        return Math.max(10, buttonX - 4 - (rowX + 4));
    }

    private int nameTextX() {
        return rowX + 4;
    }

    // ===== 焦点与输入 =====

    private List<String> focusableKeys() {
        List<String> keys = new ArrayList<>();
        if (!sessionOpen) {
            return keys;
        }
        if (toggleConfigurable()) {
            keys.add("env.natural");
            keys.add("env.history");
        }
        keys.add("env.search");
        for (EnvironmentContextOption option : filteredOptions) {
            if (rowConfigurable(option)) {
                keys.add(rowKey(option));
            }
        }
        return keys;
    }

    private static String rowKey(EnvironmentContextOption option) {
        return "env.row." + option.key();
    }

    boolean hasFocus() {
        return focusedKey != null;
    }

    boolean isTextInputFocused() {
        return "env.search".equals(focusedKey);
    }

    void clearFocus() {
        focusedKey = null;
        draggingThumb = false;
        searchBox.setFocused(false);
    }

    boolean moveFocus(int direction) {
        List<String> keys = focusableKeys();
        if (keys.isEmpty()) {
            clearFocus();
            return false;
        }
        int current = focusedKey == null ? -1 : keys.indexOf(focusedKey);
        int next;
        if (current < 0) {
            next = direction > 0 ? 0 : keys.size() - 1;
        } else {
            next = current + direction;
            if (next < 0 || next >= keys.size()) {
                return false;
            }
        }
        setFocusKey(keys.get(next), true);
        return true;
    }

    void focusFirst() {
        List<String> keys = focusableKeys();
        if (!keys.isEmpty()) {
            setFocusKey(keys.get(0), true);
        }
    }

    void focusLast() {
        List<String> keys = focusableKeys();
        if (!keys.isEmpty()) {
            setFocusKey(keys.get(keys.size() - 1), true);
        }
    }

    private void setFocusKey(String key, boolean scrollIntoView) {
        focusedKey = key;
        searchBox.setFocused("env.search".equals(key));
        if (scrollIntoView && key != null && key.startsWith("env.row.")) {
            String optionKey = key.substring("env.row.".length());
            for (int i = 0; i < filteredOptions.size(); i++) {
                if (filteredOptions.get(i).key().equals(optionKey)) {
                    scrollIntoView(i);
                    break;
                }
            }
            return;
        }
        if (scrollIntoView && stackedScroll && key != null) {
            if ("env.natural".equals(key)) {
                scrollDocRangeIntoView(0, HEADER_ROW_HEIGHT);
            } else if ("env.history".equals(key)) {
                scrollDocRangeIntoView(HEADER_ROW_HEIGHT, HEADER_ROW_HEIGHT * 2);
            } else if ("env.search".equals(key)) {
                scrollDocRangeIntoView(HEADER_ROW_HEIGHT * 2,
                        HEADER_ROW_HEIGHT * 2 + SEARCH_ROW_HEIGHT);
            }
        }
    }

    private void scrollIntoView(int index) {
        if (stackedScroll) {
            int headerH = HEADER_ROW_HEIGHT * 2 + SEARCH_ROW_HEIGHT;
            int top = headerH + 2 + index * ROW_HEIGHT;
            int bottom = top + ROW_HEIGHT;
            if (top < panelScroll) {
                panelScroll = top;
            } else if (bottom > panelScroll + viewH) {
                panelScroll = bottom - viewH;
            }
            panelScroll = clampPanelScroll(panelScroll);
            layoutFromCurrent();
            return;
        }
        int top = index * ROW_HEIGHT;
        int bottom = top + ROW_HEIGHT;
        if (top < scrollOffset) {
            scrollOffset = top;
        } else if (bottom > scrollOffset + viewportHeight) {
            scrollOffset = bottom - viewportHeight;
        }
        scrollOffset = clampScroll(scrollOffset);
    }

    /** 整页滚动模式下把文档内的纵向范围滚入视野 */
    private void scrollDocRangeIntoView(int top, int bottom) {
        if (!stackedScroll) {
            return;
        }
        if (top < panelScroll) {
            panelScroll = top;
        } else if (bottom > panelScroll + viewH) {
            panelScroll = bottom - viewH;
        }
        panelScroll = clampPanelScroll(panelScroll);
        layoutFromCurrent();
    }

    /** Esc 优先在搜索框聚焦且搜索词非空时清空并恢复列表；返回是否消费 */
    boolean handleEscape() {
        if (sessionOpen && "env.search".equals(focusedKey) && query != null && !query.isEmpty()) {
            clearSearch();
            searchBox.setFocused(true);
            return true;
        }
        return false;
    }

    boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (focusedKey == null) {
            return false;
        }
        if ("env.search".equals(focusedKey)) {
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                return false;
            }
            boolean handled = searchBox.keyPressed(keyCode, scanCode, modifiers);
            if (!suppressSearchEdit) {
                onSearchChanged();
            }
            return handled;
        }
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER
                || keyCode == GLFW.GLFW_KEY_SPACE) {
            return activateFocused();
        }
        return false;
    }

    boolean charTyped(char codePoint, int modifiers) {
        if ("env.search".equals(focusedKey)) {
            boolean handled = searchBox.charTyped(codePoint, modifiers);
            if (!suppressSearchEdit) {
                onSearchChanged();
            }
            return handled;
        }
        return focusedKey != null;
    }

    private void onSearchChanged() {
        String value = searchBox.getValue();
        if (!value.equals(query)) {
            query = value;
            applyFilter();
            scrollOffset = 0;
            panelScroll = 0;
        }
    }

    boolean activateFocused() {
        if (focusedKey == null || "env.search".equals(focusedKey)) {
            return false;
        }
        if ("env.natural".equals(focusedKey)) {
            toggleNaturalLanguage();
            return true;
        }
        if ("env.history".equals(focusedKey)) {
            cycleHistoryMode();
            return true;
        }
        String prefix = "env.row.";
        if (focusedKey.startsWith(prefix)) {
            String optionKey = focusedKey.substring(prefix.length());
            EnvironmentContextOption option = EnvironmentContextOption.byKey(optionKey);
            if (option != null && rowConfigurable(option)) {
                cycleModeUnchecked(option);
            }
            return true;
        }
        return false;
    }

    boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (!sessionOpen) {
            return false;
        }
        if (!insideView(mouseX, mouseY)) {
            return false;
        }
        if (button != 0) {
            return true;
        }
        layoutFromCurrent();
        if (inTrack(mouseX, mouseY)) {
            int thumbTop = thumbY();
            int thumbH = thumbHeight();
            if (mouseY >= thumbTop && mouseY < thumbTop + thumbH) {
                draggingThumb = true;
                dragGrabOffset = (int) mouseY - thumbTop;
            } else if (stackedScroll) {
                panelScroll = clampPanelScroll(panelScroll + (mouseY < thumbTop ? -viewH : viewH));
                layoutFromCurrent();
            } else {
                scrollOffset = clampScroll(scrollOffset + (mouseY < thumbTop ? -viewportHeight : viewportHeight));
            }
            return true;
        }
        // 搜索框
        if (mouseX >= rowX && mouseX < rowX + rowW && mouseY >= searchBoxY() && mouseY < searchBoxY() + SEARCH_ROW_HEIGHT) {
            setFocusKey("env.search", false);
            searchBox.mouseClicked(mouseX, mouseY, button);
            return true;
        }
        // 自然语言行
        if (mouseY >= naturalY() && mouseY < naturalY() + HEADER_ROW_HEIGHT) {
            if (mouseX >= rowX && mouseX < rowX + rowW) {
                if (toggleConfigurable()) {
                    setFocusKey("env.natural", false);
                    toggleNaturalLanguage();
                }
                return true;
            }
        }
        // 历史模式行
        if (mouseY >= historyY() && mouseY < historyY() + HEADER_ROW_HEIGHT) {
            if (mouseX >= rowX && mouseX < rowX + rowW) {
                if (toggleConfigurable()) {
                    setFocusKey("env.history", false);
                    cycleHistoryMode();
                }
                return true;
            }
        }
        int index = rowIndexAt(mouseX, mouseY);
        if (index >= 0) {
            EnvironmentContextOption option = filteredOptions.get(index);
            if (rowConfigurable(option)) {
                setFocusKey(rowKey(option), false);
                cycleModeUnchecked(option);
            }
            return true;
        }
        return true;
    }

    private int searchBoxY() {
        return viewY + HEADER_ROW_HEIGHT * 2 - panelScroll;
    }

    private void layoutFromCurrent() {
        // 鼠标事件前用当前几何重算布局，防止内容高度变化后命中区过期
        layout(viewX, viewY, viewW, viewH);
    }

    boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (!sessionOpen) {
            return false;
        }
        draggingThumb = false;
        if ("env.search".equals(focusedKey)) {
            searchBox.mouseReleased(mouseX, mouseY, button);
        }
        return insideView(mouseX, mouseY);
    }

    boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (!sessionOpen) {
            return false;
        }
        if (draggingThumb) {
            if (stackedScroll) {
                int range = viewH - thumbHeight();
                if (range > 0 && panelMaxScroll > 0) {
                    int thumbTop = (int) mouseY - dragGrabOffset - viewY;
                    panelScroll = clampPanelScroll(Math.round((float) thumbTop * panelMaxScroll / range));
                    layoutFromCurrent();
                }
            } else {
                int range = viewportHeight - thumbHeight();
                if (range > 0 && maxScroll > 0) {
                    int thumbTop = (int) mouseY - dragGrabOffset - listTop;
                    scrollOffset = clampScroll(Math.round((float) thumbTop * maxScroll / range));
                }
            }
            return true;
        }
        if ("env.search".equals(focusedKey)) {
            searchBox.mouseDragged(mouseX, mouseY, button, dragX, dragY);
            return true;
        }
        return insideView(mouseX, mouseY);
    }

    boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (!sessionOpen || !insideView(mouseX, mouseY)) {
            return false;
        }
        layoutFromCurrent();
        if (delta == 0.0D) {
            return true;
        }
        int rows = (int) Math.signum(delta) * SCROLL_ROWS_PER_NOTCH;
        if (stackedScroll) {
            if (panelMaxScroll > 0) {
                panelScroll = clampPanelScroll(panelScroll - rows * ROW_HEIGHT);
                layoutFromCurrent();
            }
        } else if (maxScroll > 0) {
            scrollOffset = clampScroll(scrollOffset - rows * ROW_HEIGHT);
        }
        return true;
    }

    private boolean insideView(double mouseX, double mouseY) {
        return mouseX >= viewX && mouseX < viewX + viewW && mouseY >= viewY && mouseY < viewY + viewH;
    }

    private boolean inTrack(double mouseX, double mouseY) {
        return mouseX >= trackX && mouseX < trackX + TRACK_WIDTH
                && mouseY >= trackTop() && mouseY < trackBottom();
    }

    private int rowIndexAt(double mouseX, double mouseY) {
        if (mouseY < listTop || mouseY >= listBottom) {
            return -1;
        }
        if (mouseX < rowX || mouseX >= rowX + rowW) {
            return -1;
        }
        for (int i = 0; i < filteredOptions.size(); i++) {
            if (!rowVisible(i)) {
                continue;
            }
            int y = rowScreenY(i);
            if (mouseY >= y && mouseY < y + ROW_HEIGHT) {
                return i;
            }
        }
        return -1;
    }

    private int rowNameIndexAt(double mouseX, double mouseY) {
        if (mouseY < listTop || mouseY >= listBottom || mouseX < rowX || mouseX >= rowX + rowW) {
            return -1;
        }
        for (int i = 0; i < filteredOptions.size(); i++) {
            if (!rowVisible(i)) {
                continue;
            }
            int y = rowScreenY(i);
            if (mouseY < y || mouseY >= y + ROW_HEIGHT) {
                continue;
            }
            String name = Component.translatable(nameKey(filteredOptions.get(i))).getString();
            String drawn = SetupUi.ellipsize(font, name, nameWidth());
            if (mouseX >= nameTextX() && mouseX < nameTextX() + font.width(drawn)) {
                return i;
            }
        }
        return -1;
    }

    private int rowButtonIndexAt(double mouseX, double mouseY) {
        if (mouseY < listTop || mouseY >= listBottom) {
            return -1;
        }
        if (mouseX < buttonX || mouseX >= buttonX + buttonW) {
            return -1;
        }
        for (int i = 0; i < filteredOptions.size(); i++) {
            if (!rowVisible(i)) {
                continue;
            }
            int y = rowScreenY(i);
            if (mouseY >= y && mouseY < y + ROW_HEIGHT) {
                return i;
            }
        }
        return -1;
    }

    // ===== 渲染 =====

    void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick, boolean modal) {
        if (!sessionOpen) {
            return;
        }
        layoutFromCurrent();
        boolean hoverEnabled = !modal && insideView(mouseX, mouseY);
        int effMouseX = hoverEnabled ? mouseX : -10000;
        int effMouseY = hoverEnabled ? mouseY : -10000;

        if (stackedScroll) {
            graphics.enableScissor(viewX, viewY, viewX + viewW, viewY + viewH);
        }
        renderHeader(graphics, effMouseX, effMouseY);
        renderList(graphics, effMouseX, effMouseY, modal);
        renderFooter(graphics);
        if (stackedScroll) {
            graphics.disableScissor();
        }
    }

    private void renderHeader(GuiGraphics graphics, int mouseX, int mouseY) {
        boolean configurable = toggleConfigurable();
        String reasonKey = toggleReasonKey();
        // 自然语言
        renderFixedRow(graphics, naturalY(),
                Component.translatable("config.maid_self_talk.screen.player_settings.context.natural_language"),
                ServerSettingsPanel.onOff(naturalLanguageEnabled), true,
                configurable, "env.natural", mouseX, mouseY, reasonKey);
        // 历史模式
        renderFixedRow(graphics, historyY(),
                Component.translatable("config.maid_self_talk.screen.player_settings.context.history"),
                Component.translatable(historyModeKey(historyMode)), false,
                configurable, "env.history", mouseX, mouseY, reasonKey);

        // 搜索框
        int sy = searchBoxY();
        boolean focused = "env.search".equals(focusedKey);
        boolean hovered = mouseX >= rowX && mouseX < rowX + rowW && mouseY >= sy && mouseY < sy + SEARCH_ROW_HEIGHT;
        int border = focused ? SetupUi.C_INPUT_FOCUS : (hovered ? SetupUi.C_INPUT_BORDER : 0xFF5B5A6A);
        graphics.fill(rowX, sy + 3, rowX + rowW, sy + 3 + 20, border);
        graphics.fill(rowX + 1, sy + 4, rowX + rowW - 1, sy + 22, SetupUi.C_INPUT);
        if (focused) {
            graphics.fill(rowX + 2, sy + 5, rowX + rowW - 2, sy + 6, 0xFF10101B);
        }
        placeSearchBox();
        searchBox.render(graphics, hovered ? mouseX : -10000, hovered ? mouseY : -10000, 0.0F);
    }

    private void renderFixedRow(GuiGraphics graphics, int y, Component label, Component buttonLabel,
                                boolean toggleColors, boolean configurable, String focusKey,
                                int mouseX, int mouseY, String reasonKey) {
        boolean focused = focusKey.equals(focusedKey);
        boolean hoveredRow = mouseX >= rowX && mouseX < rowX + rowW && mouseY >= y && mouseY < y + HEADER_ROW_HEIGHT;
        boolean hoveredBtn = mouseX >= buttonX && mouseX < buttonX + buttonW
                && mouseY >= y + 3 && mouseY < y + 3 + BUTTON_HEIGHT;
        String name = label.getString();
        String drawn = SetupUi.ellipsize(font, name, nameWidth());
        graphics.drawString(font, drawn, nameTextX(), y + (HEADER_ROW_HEIGHT - font.lineHeight) / 2,
                configurable ? SetupUi.C_TEXT : SetupUi.C_MUTED, true);
        if (toggleColors) {
            SetupUi.drawButton(graphics, font, buttonX, y + 3, buttonW, BUTTON_HEIGHT,
                    buttonLabel, SetupUi.ButtonStyle.TOGGLE, hoveredBtn, focused, configurable);
        } else {
            SetupUi.drawColoredButton(graphics, font, buttonX, y + 3, buttonW, BUTTON_HEIGHT,
                    buttonLabel, SetupUi.C_TEXT, hoveredBtn, focused, configurable);
        }
    }

    private void renderList(GuiGraphics graphics, int mouseX, int mouseY, boolean modal) {
        if (viewportHeight <= 0) {
            return;
        }
        // 列表区边框与背景
        graphics.fill(rowX - 4, listTop, trackX - 4, listTop + 1, 0xFF191924);
        graphics.fill(rowX - 4, listBottom - 1, trackX - 4, listBottom, 0xFF191924);
        if (filteredOptions.isEmpty()) {
            String empty = Component.translatable(
                    "config.maid_self_talk.screen.player_settings.context.search.empty").getString();
            graphics.drawString(font, empty, rowX + 2, listTop + 8, SetupUi.C_MUTED, true);
            // 矮屏整页滚动时下方仍有底栏，空结果也继续绘制整页滚动条
            if (!stackedScroll) {
                return;
            }
        } else {
            if (!stackedScroll) {
                graphics.enableScissor(rowX - 4, listTop, trackX - 4, listBottom);
            }
            for (int i = 0; i < filteredOptions.size(); i++) {
                if (!rowVisible(i)) {
                    continue;
                }
                int y = rowScreenY(i);
                if (y + ROW_HEIGHT < listTop || y > listBottom) {
                    continue;
                }
                if (stackedScroll && (y + ROW_HEIGHT <= viewY || y >= viewY + viewH)) {
                    continue;
                }
                EnvironmentContextOption option = filteredOptions.get(i);
                boolean configurable = rowConfigurable(option);
                boolean hoveredRow = !modal && configurable && mouseX >= rowX && mouseX < rowX + rowW
                        && mouseY >= y && mouseY < y + ROW_HEIGHT;
                if (hoveredRow) {
                    graphics.fill(rowX, y, rowX + rowW, y + ROW_HEIGHT - 1, 0xFF393948);
                } else {
                    graphics.fill(rowX, y + ROW_HEIGHT - 1, rowX + rowW, y + ROW_HEIGHT, 0xFF454555);
                }
                String name = Component.translatable(nameKey(option)).getString();
                String drawn = SetupUi.ellipsize(font, name, nameWidth());
                graphics.drawString(font, drawn, nameTextX(), y + (ROW_HEIGHT - font.lineHeight) / 2,
                        configurable ? SetupUi.C_TEXT : 0xFFA2A1B2, true);

                EnvironmentContextMode mode = modes.getOrDefault(option.key(), option.defaultMode());
                Component label = Component.translatable(modeKey(mode));
                int color = switch (mode) {
                    case RANDOM -> SetupUi.C_HI;
                    case ALWAYS -> SetupUi.C_GREEN;
                    case NEVER -> SetupUi.C_RED;
                };
                boolean focused = rowKey(option).equals(focusedKey);
                boolean hoveredBtn = !modal && mouseX >= buttonX && mouseX < buttonX + buttonW
                        && mouseY >= y && mouseY < y + ROW_HEIGHT;
                SetupUi.drawColoredButton(graphics, font, buttonX, y + 3, buttonW, BUTTON_HEIGHT,
                        label, color, hoveredBtn, focused, configurable);
            }
            if (!stackedScroll) {
                graphics.disableScissor();
            }
        }

        // 滚动条
        graphics.fill(trackX, trackTop(), trackX + TRACK_WIDTH, trackBottom(), 0xFF191921);
        if (stackedScroll ? panelMaxScroll > 0 : maxScroll > 0) {
            int h = thumbHeight();
            int ty = thumbY();
            graphics.fill(trackX + 1, ty, trackX + TRACK_WIDTH - 1, ty + h, 0xFF878699);
        }
    }

    private void renderFooter(GuiGraphics graphics) {
        int y = footerTop + 3;
        for (String line : footerLines) {
            graphics.drawString(font, line, rowX + 2, y, SetupUi.C_MUTED, true);
            y += font.lineHeight;
        }
    }

    // ===== 浮层提示 =====

    boolean renderTooltip(GuiGraphics graphics, int mouseX, int mouseY,
                          int screenWidth, int screenHeight, boolean modal) {
        if (!sessionOpen || modal || !insideView(mouseX, mouseY)) {
            return false;
        }
        layoutFromCurrent();
        boolean configurable = toggleConfigurable();
        String reasonKey = toggleReasonKey();

        // 固定行按钮/标签
        if (mouseY >= naturalY() && mouseY < naturalY() + HEADER_ROW_HEIGHT
                && mouseX >= rowX && mouseX < rowX + rowW) {
            List<Component> lines = fixedRowTooltip(naturalTooltipLines(), reasonKey);
            SetupUi.renderTooltip(graphics, font, lines, screenWidth, screenHeight, mouseX, mouseY);
            return true;
        }
        if (mouseY >= historyY() && mouseY < historyY() + HEADER_ROW_HEIGHT
                && mouseX >= rowX && mouseX < rowX + rowW) {
            List<Component> lines = fixedRowTooltip(historyTooltipLines(), reasonKey);
            SetupUi.renderTooltip(graphics, font, lines, screenWidth, screenHeight, mouseX, mouseY);
            return true;
        }
        int btnIndex = rowButtonIndexAt(mouseX, mouseY);
        if (btnIndex >= 0) {
            EnvironmentContextOption option = filteredOptions.get(btnIndex);
            String reason = disabledReasonKey(option);
            List<Component> lines;
            if (reason != null) {
                lines = List.of(Component.translatable(reason));
            } else {
                EnvironmentContextMode def = option.defaultMode();
                lines = new ArrayList<>();
                lines.add(Component.translatable(
                        "config.maid_self_talk.screen.player_settings.context.row.mode"));
                lines.add(Component.literal(Component.translatable(
                        "config.maid_self_talk.screen.player_settings.context.default_value",
                        Component.translatable(modeKey(def)).getString()).getString()));
            }
            SetupUi.renderTooltip(graphics, font, lines, screenWidth, screenHeight, mouseX, mouseY);
            return true;
        }
        int nameIndex = rowNameIndexAt(mouseX, mouseY);
        if (nameIndex >= 0) {
            EnvironmentContextOption option = filteredOptions.get(nameIndex);
            String fullName = Component.translatable(nameKey(option)).getString();
            boolean truncated = font.width(fullName) > nameWidth();
            List<Component> lines = new ArrayList<>();
            if (truncated) {
                lines.add(Component.literal(fullName));
            }
            String descKey = rowDescriptionKey(option);
            if (descKey != null) {
                if (truncated) {
                    lines.add(Component.empty());
                }
                lines.add(Component.translatable(descKey));
            }
            if (!lines.isEmpty()) {
                SetupUi.renderTooltip(graphics, font, lines, screenWidth, screenHeight, mouseX, mouseY);
                return true;
            }
        }
        return false;
    }

    private List<Component> fixedRowTooltip(List<Component> help, String reasonKey) {
        if (reasonKey != null) {
            return List.of(Component.translatable(reasonKey));
        }
        return help;
    }

    private List<Component> naturalTooltipLines() {
        List<Component> lines = new ArrayList<>();
        lines.add(Component.translatable(
                "config.maid_self_talk.screen.player_settings.context.natural_language.tip"));
        lines.add(Component.empty());
        lines.add(Component.translatable(
                        "config.maid_self_talk.screen.player_settings.context.natural_language.warning")
                .withStyle(ChatFormatting.GOLD));
        return lines;
    }

    private List<Component> historyTooltipLines() {
        List<Component> lines = new ArrayList<>();
        lines.add(Component.translatable(
                "config.maid_self_talk.screen.player_settings.context.history.description"));
        lines.add(Component.empty());
        lines.add(Component.translatable(
                        "config.maid_self_talk.screen.player_settings.context.history.warning")
                .withStyle(ChatFormatting.GOLD));
        return lines;
    }
}