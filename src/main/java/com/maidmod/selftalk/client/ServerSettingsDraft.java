package com.maidmod.selftalk.client;

import com.maidmod.selftalk.ServerSetting;
import net.minecraft.network.chat.Component;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 服务器设置页的纯数据草稿：基线、原始输入、校验、变更检测与保存回包合并。
 * <p>
 * 不接触布局与网络。数值按显示单位编辑，打包时换回存储侧口径；
 * 非法输入保留原文并计入未保存，不被强制改写。
 */
final class ServerSettingsDraft {

    /** 语言代码格式规则（与 SelfTalkContexts#sanitizeLanguage 一致）；格式有误不阻塞保存 */
    private static final Pattern LANGUAGE_PATTERN = Pattern.compile("^[A-Za-z]{2,3}(_[A-Za-z]{2,4})?$");
    private static final Pattern INT_PATTERN = Pattern.compile("^\\d+$");
    private static final Pattern DECIMAL_PATTERN = Pattern.compile("^(?:\\d+(?:\\.\\d*)?|\\.\\d+)$");

    /** 保存结果判定（供面板更新提示与合并策略） */
    enum ApplyMode {
        /** 查询/成功等整页重建：丢弃草稿，全部使用权威值 */
        REBUILD,
        /** 校验或保存失败：更新基线，保留仍未生效的本地输入 */
        PRESERVE_FAILED
    }

    boolean canEdit;
    boolean hasSnapshot;
    /** 启动时实际注册状态：ID 3/39/40 对应的布尔 */
    boolean registeredPauseTools;
    boolean registeredIdentityContext;
    boolean registeredIdentityTool;

    /** 权威基线（存储侧口径） */
    final Object[] baseline = new Object[ServerSetting.COUNT];
    /** 文本类草稿（按显示单位，数字与语言原文）；布尔字段不使用此数组 */
    final String[] raw = new String[ServerSetting.COUNT];
    /** 布尔草稿（ID 0~4 等开关与勾选框） */
    final boolean[] boolDraft = new boolean[ServerSetting.COUNT];

    ServerSettingsDraft() {
        for (ServerSetting setting : ServerSetting.values()) {
            baseline[setting.id()] = setting.defaultValue();
        }
    }

    record Snapshot(boolean canEdit, boolean registeredPauseTools, boolean registeredIdentityContext,
                    boolean registeredIdentityTool, Object[] values) {
    }

    /** 首次有效回包：建立只读基线与可编辑副本 */
    void loadSnapshot(Snapshot snapshot, ApplyMode mode) {
        this.canEdit = snapshot.canEdit();
        this.registeredPauseTools = snapshot.registeredPauseTools();
        this.registeredIdentityContext = snapshot.registeredIdentityContext();
        this.registeredIdentityTool = snapshot.registeredIdentityTool();
        Object[] incoming = snapshot.values();
        if (mode == ApplyMode.REBUILD || !hasSnapshot) {
            System.arraycopy(incoming, 0, baseline, 0, ServerSetting.COUNT);
            rebuildFromBaseline();
            this.hasSnapshot = true;
            return;
        }
        Object[] oldBaseline = baseline.clone();
        Map<Integer, Object> sent = new LinkedHashMap<>(lastSentTargets);
        System.arraycopy(incoming, 0, baseline, 0, ServerSetting.COUNT);
        for (ServerSetting setting : ServerSetting.values()) {
            int id = setting.id();
            Object newBase = incoming[id];
            if (setting.type() == ServerSetting.Type.BOOLEAN) {
                boolean localChanged = boolDraft[id] != (Boolean) oldBaseline[id];
                Boolean sentValue = sent.containsKey(id) ? (Boolean) sent.get(id) : null;
                if (sentValue != null && sentValue.equals(newBase)) {
                    // 已实际写入：按回包显示
                    boolDraft[id] = (Boolean) newBase;
                } else if (!localChanged) {
                    boolDraft[id] = (Boolean) newBase;
                }
                // 否则保留本地仍未生效的修改
            } else {
                boolean localChanged = !isUnchangedFrom(setting, raw[id], oldBaseline[id]);
                Object sentValue = sent.get(id);
                if (sentValue != null && valuesEqual(setting, sentValue, newBase)) {
                    resetTextFromBaseline(setting, newBase);
                } else if (!localChanged) {
                    resetTextFromBaseline(setting, newBase);
                }
                // 否则保留原文（含非法输入）
            }
        }
        this.hasSnapshot = true;
    }

    /** 放弃更改 / 回包重建：按当前权威基线重建全部输入 */
    void rebuildFromBaseline() {
        for (ServerSetting setting : ServerSetting.values()) {
            int id = setting.id();
            Object base = baseline[id];
            if (setting.type() == ServerSetting.Type.BOOLEAN) {
                boolDraft[id] = (Boolean) base;
            } else {
                resetTextFromBaseline(setting, base);
            }
        }
    }

    private void resetTextFromBaseline(ServerSetting setting, Object base) {
        raw[setting.id()] = formatDisplayValue(setting, base);
    }

    /** 单项恢复默认：改草稿，不写基线 */
    void resetField(ServerSetting setting) {
        Object def = setting.defaultValue();
        int id = setting.id();
        if (setting.type() == ServerSetting.Type.BOOLEAN) {
            boolDraft[id] = (Boolean) def;
        } else {
            raw[id] = formatDisplayValue(setting, def);
        }
    }

    // ===== 无效字段记录（界面滚动定位等使用；值从 raw/bool 派生） =====

    /** 最近一次 Set 的目标快照（保留用于校验/保存失败合并与超时对账） */
    Map<Integer, Object> lastSentTargets = Map.of();

    // ===== 格式化 =====

    static String formatDisplayValue(ServerSetting setting, Object storageValue) {
        if (setting.type() == ServerSetting.Type.BOOLEAN) {
            return Boolean.TRUE.equals(storageValue) ? "true" : "false";
        }
        if (setting.type() == ServerSetting.Type.STRING) {
            return storageValue == null ? "" : storageValue.toString();
        }
        double display = displayNumber(setting, storageValue);
        if (setting.type() == ServerSetting.Type.INT) {
            return Long.toString(Math.round(display));
        }
        return formatDecimal(display);
    }

    static double displayNumber(ServerSetting setting, Object storageValue) {
        if (storageValue instanceof Number number) {
            double value = number.doubleValue();
            return setting.percent() ? cleanPercent(value * 100.0D) : value;
        }
        return 0.0D;
    }

    /** 去掉浮点尾差（15 位有效数字足够覆盖 0~1 的百分比换算），再输出十进制字符串 */
    private static double cleanPercent(double value) {
        return new BigDecimal(Double.toString(value))
                .round(new MathContext(15))
                .doubleValue();
    }

    static String formatDecimal(double value) {
        if (!Double.isFinite(value)) {
            return "";
        }
        BigDecimal decimal = new BigDecimal(Double.toString(value))
                .round(new MathContext(15))
                .stripTrailingZeros();
        return decimal.toPlainString();
    }

    // ===== 校验与解析 =====

    /** 文本类字段的显示单位输入解析为存储侧值；非法返回 null */
    Object parseText(ServerSetting setting, String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        if (setting.type() == ServerSetting.Type.STRING) {
            return text.length() <= ServerSetting.MAX_TEXT_LENGTH ? text : null;
        }
        if (setting.type() == ServerSetting.Type.INT) {
            if (!INT_PATTERN.matcher(trimmed).matches()) {
                return null;
            }
            long value;
            try {
                value = Long.parseLong(trimmed);
            } catch (NumberFormatException e) {
                return null;
            }
            if (value < Math.ceil(setting.min()) || value > Math.floor(setting.max())) {
                return null;
            }
            return (int) value;
        }
        if (setting.type() == ServerSetting.Type.DOUBLE) {
            if (!DECIMAL_PATTERN.matcher(trimmed).matches()) {
                return null;
            }
            double value;
            try {
                value = Double.parseDouble(trimmed);
            } catch (NumberFormatException e) {
                return null;
            }
            if (!Double.isFinite(value) || value < setting.min() || value > setting.max()) {
                return null;
            }
            double stored = setting.percent() ? value / 100.0D : value;
            if (!Double.isFinite(stored) || stored < setting.storedMin() || stored > setting.storedMax()) {
                return null;
            }
            return stored;
        }
        return null;
    }

    /** 当前字段的存储侧目标值；文本非法或布尔返回 null（布尔用 boolDraft） */
    Object currentValue(ServerSetting setting) {
        int id = setting.id();
        if (setting.type() == ServerSetting.Type.BOOLEAN) {
            return boolDraft[id];
        }
        return parseText(setting, raw[id]);
    }

    private Object rawValueForCompare(ServerSetting setting) {
        int id = setting.id();
        if (setting.type() == ServerSetting.Type.BOOLEAN) {
            return boolDraft[id];
        }
        return parseText(setting, raw[id]);
    }

    private boolean isUnchangedFrom(ServerSetting setting, String text, Object baseValue) {
        if (setting.type() == ServerSetting.Type.BOOLEAN) {
            return false;
        }
        Object parsed = parseText(setting, text);
        if (setting.type() == ServerSetting.Type.STRING) {
            // 字符串直接比较原文（不裁剪）
            return text != null && text.equals(baseValue);
        }
        return parsed != null && valuesEqual(setting, parsed, baseValue);
    }

    /**
     * 按页面显示口径比较两个值：显示结果相同的浮点写法视为未改动，
     * 避免百分比正反换算的尾差把未编辑字段算作变更；类型与字符串仍严格比较。
     */
    static boolean valuesEqual(ServerSetting setting, Object left, Object right) {
        if (left == null || right == null) {
            return false;
        }
        if (setting.type() == ServerSetting.Type.DOUBLE) {
            double leftValue = ((Number) left).doubleValue();
            double rightValue = ((Number) right).doubleValue();
            if (Double.compare(leftValue, rightValue) == 0) {
                return true;
            }
            return formatDecimal(displayNumber(setting, leftValue))
                    .equals(formatDecimal(displayNumber(setting, rightValue)));
        }
        return left.equals(right);
    }

    boolean isFieldDirty(ServerSetting setting) {
        int id = setting.id();
        if (setting.type() == ServerSetting.Type.BOOLEAN) {
            return boolDraft[id] != (Boolean) baseline[id];
        }
        Object parsed = rawValueForCompare(setting);
        if (setting.type() == ServerSetting.Type.STRING) {
            return raw[id] == null || !raw[id].equals(baseline[id]);
        }
        // 非法输入视为未保存（与 H 的 dirty 一致）
        if (parsed == null) {
            return true;
        }
        return !valuesEqual(setting, parsed, baseline[id]);
    }

    boolean isDirty() {
        for (ServerSetting setting : ServerSetting.values()) {
            if (isFieldDirty(setting)) {
                return true;
            }
        }
        return false;
    }

    /** 字段校验错误文本；无错误返回 null */
    Component errorFor(ServerSetting setting) {
        if (setting.type() == ServerSetting.Type.BOOLEAN || setting.type() == ServerSetting.Type.STRING) {
            return null;
        }
        Object parsed = parseText(setting, raw[setting.id()]);
        String errorKey = setting.type() == ServerSetting.Type.INT
                ? "config.maid_self_talk.screen.server_settings.error.integer"
                : "config.maid_self_talk.screen.server_settings.error.decimal";
        if (parsed == null) {
            return Component.translatable(errorKey,
                    formatDecimal(setting.min()), formatDecimal(setting.max()));
        }
        // 间隔倒置：仅当两端都合法时判定，错误标在最长间隔一侧
        for (int[] pair : ServerSetting.INTERVAL_PAIRS) {
            if (pair[1] != setting.id()) {
                continue;
            }
            ServerSetting minSetting = ServerSetting.byId(pair[0]);
            ServerSetting maxSetting = ServerSetting.byId(pair[1]);
            Object minValue = parseText(minSetting, raw[pair[0]]);
            Object maxValue = parseText(maxSetting, raw[pair[1]]);
            if (minValue != null && maxValue != null
                    && ((Number) minValue).doubleValue() > ((Number) maxValue).doubleValue()) {
                return Component.translatable(
                        "config.maid_self_talk.screen.server_settings.error.interval");
            }
        }
        return null;
    }

    boolean hasErrors() {
        return firstErrorId() >= 0;
    }

    /** 按固定 ID 顺序返回首个错误字段，没有返回 -1 */
    int firstErrorId() {
        for (ServerSetting setting : ServerSetting.values()) {
            if (errorFor(setting) != null) {
                return setting.id();
            }
        }
        return -1;
    }

    /** 语言格式提示（非阻塞）：格式有误时返回提示文本，合法返回 null */
    Component languageFormatWarning() {
        String value = raw[ServerSetting.SELF_TALK_LANGUAGE.id()];
        if (value == null || LANGUAGE_PATTERN.matcher(value).matches()) {
            return null;
        }
        return Component.translatable(
                "config.maid_self_talk.screen.server_settings.error.language_format");
    }

    /** 当前草稿可否保存（不含等待态/权限外部状态） */
    boolean canSaveDraft() {
        return hasSnapshot && canEdit && isDirty() && !hasErrors();
    }

    /** 只冻结有变化的字段，按 ID 升序返回一致目标值 */
    Map<Integer, Object> buildTargets() {
        Map<Integer, Object> targets = new LinkedHashMap<>();
        for (ServerSetting setting : ServerSetting.values()) {
            int id = setting.id();
            if (setting.type() == ServerSetting.Type.BOOLEAN) {
                boolean value = boolDraft[id];
                if (value != (Boolean) baseline[id]) {
                    targets.put(id, value);
                }
            } else if (setting.type() == ServerSetting.Type.STRING) {
                String value = raw[id];
                if (value != null && !value.equals(baseline[id])) {
                    targets.put(id, value);
                }
            } else {
                Object parsed = parseText(setting, raw[id]);
                if (parsed != null && !valuesEqual(setting, parsed, baseline[id])) {
                    targets.put(id, parsed);
                }
            }
        }
        return targets;
    }

    /** 本次目标是否全部与回包权威值吻合（超时对账用） */
    boolean allTargetsMatch(Map<Integer, Object> targets, Object[] authoritative) {
        for (Map.Entry<Integer, Object> entry : targets.entrySet()) {
            ServerSetting setting = ServerSetting.byId(entry.getKey());
            if (setting == null || !valuesEqual(setting, entry.getValue(), authoritative[entry.getKey()])) {
                return false;
            }
        }
        return true;
    }

    // ===== 启动注册差异（ID 3/39/40） =====

    private boolean registeredValue(int id) {
        return switch (id) {
            case 3 -> registeredPauseTools;
            case 39 -> registeredIdentityContext;
            case 40 -> registeredIdentityTool;
            default -> false;
        };
    }

    boolean restartDiffPause() {
        return boolDraft[3] != registeredPauseTools;
    }

    boolean restartDiffIdentity() {
        return boolDraft[39] != registeredIdentityContext || boolDraft[40] != registeredIdentityTool;
    }

    boolean needsRestart() {
        return restartDiffPause() || restartDiffIdentity();
    }

    /** 重启提示主体文案：区分主动发言暂停 / 附近女仆身份 / 两者 */
    Component restartSubject() {
        boolean pause = restartDiffPause();
        boolean identity = restartDiffIdentity();
        if (pause && identity) {
            return Component.translatable(
                    "config.maid_self_talk.screen.server_settings.restart.both");
        }
        if (pause) {
            return Component.translatable(
                    "config.maid_self_talk.screen.server_settings.restart.pause");
        }
        return Component.translatable(
                "config.maid_self_talk.screen.server_settings.restart.identity");
    }

    boolean fieldRestartDiff(ServerSetting setting) {
        return switch (setting.id()) {
            case 3 -> boolDraft[3] != registeredPauseTools;
            case 39 -> boolDraft[39] != registeredIdentityContext;
            case 40 -> boolDraft[40] != registeredIdentityTool;
            default -> false;
        };
    }
}
