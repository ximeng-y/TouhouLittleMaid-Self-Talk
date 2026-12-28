package com.maidmod.selftalk.client;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;

/**
 * C 版女仆设置界面共用的像素风格绘制工具：配色、边框、按钮、图标、像素头像与浮层提示。
 * <p>
 * 不依赖任何额外字体或网页素材；所有图标由本地 8×8 像素点阵绘制。
 */
final class SetupUi {

    // ===== H 配色 =====
    static final int C_BACKDROP = 0xA8101018;
    static final int C_INK = 0xFF101019;
    static final int C_OUTLINE = 0xFF89849D;
    static final int C_FRAME = 0xFF41404F;
    static final int C_BAR = 0xFF373744;
    static final int C_NAV = 0xFF252531;
    static final int C_BASE = 0xFF2C2C39;
    static final int C_FOOT = 0xFF373743;
    static final int C_LINE = 0xFF515160;
    static final int C_TEXT = 0xFFF4F4FB;
    static final int C_MUTED = 0xFFB7BACB;
    static final int C_HI = 0xFFE0D8FF;
    static final int C_GOLD = 0xFFFFD280;
    static final int C_GREEN = 0xFFABEFAC;
    static final int C_RED = 0xFFFFADAC;
    static final int C_VIOLET = 0xFFB49BF6;
    static final int C_ERROR = 0xFFFFA29B;
    static final int C_BTN = 0xFF555565;
    static final int C_BTN_HOVER = 0xFF736B91;
    static final int C_BTN_DISABLED = 0xFF363642;
    static final int C_BTN_DISABLED_TEXT = 0xFF9696A7;
    static final int C_PRIMARY = 0xFF706091;
    static final int C_PRIMARY_HOVER = 0xFF7E6BA8;
    static final int C_PRIMARY_DISABLED = 0xFF454052;
    static final int C_PRIMARY_DISABLED_TEXT = 0xFFAAA4B7;
    static final int C_INPUT = 0xFF191923;
    static final int C_INPUT_BORDER = 0xFF79788C;
    static final int C_INPUT_FOCUS = 0xFFD6C4FF;
    static final int C_TOOLTIP_BG = 0xFF170E23;
    static final int C_TOOLTIP_BORDER = 0xFF7B4FBD;
    static final int C_TOOLTIP_TEXT = 0xFFEEE9F8;

    static final int TOOLTIP_MAX_WIDTH = 190;
    /** 浮层提示的独立 Z 层：高于页面内容的 0，低于原版 tooltip 的 400 */
    static final float TOOLTIP_Z = 350.0F;

    private SetupUi() {
    }

    // ===== 基础绘制 =====

    static void drawBackdrop(GuiGraphics graphics, int width, int height) {
        graphics.fill(0, 0, width, height, C_BACKDROP);
    }

    /** 像素边框面板：外黑框 + 淡紫内描边 + 底色 */
    static void drawFrame(GuiGraphics graphics, int x, int y, int w, int h, int background) {
        graphics.fill(x, y, x + w, y + h, C_INK);
        if (w > 4 && h > 4) {
            graphics.fill(x + 2, y + 2, x + w - 2, y + h - 2, C_OUTLINE);
            graphics.fill(x + 3, y + 3, x + w - 3, y + h - 3, background);
        }
    }

    static void drawInnerPanel(GuiGraphics graphics, int x, int y, int w, int h, int background) {
        graphics.fill(x, y, x + w, y + h, background);
        graphics.fill(x, y, x + w, y + 1, C_INK);
        graphics.fill(x, y + h - 1, x + w, y + h, C_INK);
        graphics.fill(x, y, x + 1, y + h, C_INK);
        graphics.fill(x + w - 1, y, x + w, y + h, C_INK);
    }

    static String ellipsize(Font font, String text, int maxWidth) {
        if (text == null || maxWidth <= 0 || font.width(text) <= maxWidth) {
            return text == null ? "" : text;
        }
        String ellipsis = "…";
        int ellipsisWidth = font.width(ellipsis);
        StringBuilder sb = new StringBuilder();
        int width = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            int charWidth = font.width(String.valueOf(c));
            if (width + charWidth + ellipsisWidth > maxWidth) {
                break;
            }
            sb.append(c);
            width += charWidth;
        }
        return sb + ellipsis;
    }

    /** 按像素宽度硬换行并返回文本行；保留原始换行与空行 */
    static List<String> wrapText(Font font, String text, int maxWidth) {
        List<String> lines = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            lines.add("");
            return lines;
        }
        int width = Math.max(1, maxWidth);
        String[] paragraphs = text.split("\n", -1);
        for (String paragraph : paragraphs) {
            if (paragraph.isEmpty()) {
                lines.add("");
                continue;
            }
            List<FormattedCharSequence> split = font.split(Component.literal(paragraph), width);
            if (split.isEmpty()) {
                lines.add("");
            } else {
                for (FormattedCharSequence seq : split) {
                    StringBuilder sb = new StringBuilder();
                    seq.accept((index, style, codePoint) -> {
                        sb.appendCodePoint(codePoint);
                        return true;
                    });
                    lines.add(sb.toString());
                }
            }
        }
        return lines;
    }

    /** 绘制多行文本并返回占用高度 */
    static int drawWrapped(GuiGraphics graphics, Font font, String text, int x, int y, int maxWidth, int color) {
        List<String> lines = wrapText(font, text, maxWidth);
        int lineY = y;
        for (String line : lines) {
            graphics.drawString(font, line, x, lineY, color, true);
            lineY += font.lineHeight;
        }
        return lines.size() * font.lineHeight;
    }

    static int wrappedHeight(Font font, String text, int maxWidth) {
        return wrapText(font, text, maxWidth).size() * font.lineHeight;
    }

    // ===== 按钮 =====

    enum ButtonStyle {
        NORMAL, PRIMARY, NAV, CLOSE, TINY, TOGGLE
    }

    static boolean inRect(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    static void drawButton(GuiGraphics graphics, Font font, int x, int y, int w, int h,
                           Component label, ButtonStyle style, boolean hovered, boolean focused, boolean enabled) {
        boolean highlight = enabled && (hovered || focused);
        switch (style) {
            case NAV -> drawNavButton(graphics, font, x, y, w, h, label, focused, hovered, enabled, false);
            case CLOSE -> {
                int bg = highlight ? 0xFF944F60 : 0xFF474755;
                if (!enabled) {
                    bg = C_BTN_DISABLED;
                }
                graphics.fill(x, y, x + w, y + h, C_INK);
                graphics.fill(x + 1, y + 1, x + w - 1, y + h - 1, bg);
                if (highlight) {
                    graphics.fill(x + 1, y + 1, x + w - 1, y + 2, 0xFFF8B3BD);
                }
                drawIcon(graphics, Icon.CLOSE, x + (w - 8) / 2, y + (h - 8) / 2,
                        enabled ? C_TEXT : C_BTN_DISABLED_TEXT, false);
            }
            case TINY -> {
                graphics.fill(x, y, x + w, y + h, C_INK);
                graphics.fill(x + 1, y + 1, x + w - 1, y + h - 1, 0xFF2C2C39);
                if (highlight) {
                    drawBorder(graphics, x, y, w, h, C_TEXT);
                } else {
                    drawBorder(graphics, x, y, w, h, enabled ? 0xFF706D7D : 0xFF444453);
                }
                drawIcon(graphics, Icon.RESET, x + (w - 8) / 2, y + (h - 8) / 2,
                        enabled ? C_TEXT : 0xFF777785, false);
            }
            case PRIMARY, TOGGLE -> {
                int bg;
                int textColor = C_TEXT;
                if (!enabled) {
                    bg = style == ButtonStyle.PRIMARY ? C_PRIMARY_DISABLED : C_BTN_DISABLED;
                    textColor = style == ButtonStyle.PRIMARY ? C_PRIMARY_DISABLED_TEXT : C_BTN_DISABLED_TEXT;
                } else {
                    bg = highlight ? C_PRIMARY_HOVER : C_PRIMARY;
                    if (style == ButtonStyle.TOGGLE) {
                        bg = highlight ? C_PRIMARY_HOVER : C_BTN;
                        textColor = toggleColor(label, false);
                    }
                }
                graphics.fill(x, y, x + w, y + h, C_INK);
                graphics.fill(x + 1, y + 1, x + w - 1, y + h - 1, bg);
                if (enabled) {
                    int edge = style == ButtonStyle.PRIMARY ? 0xFF171425 : C_INK;
                    drawBorder(graphics, x, y, w, h, edge);
                    if (style == ButtonStyle.PRIMARY) {
                        graphics.fill(x + 2, y + 2, x + w - 2, y + 3, 0xFFC3A9F5);
                    } else {
                        graphics.fill(x + 2, y + 2, x + w - 2, y + 3, 0x33FFFFFF);
                    }
                }
                drawCentered(graphics, font, label, x + w / 2, y + (h - 8) / 2, textColor);
            }
            default -> {
                int bg;
                int textColor = C_TEXT;
                if (!enabled) {
                    bg = C_BTN_DISABLED;
                    textColor = C_BTN_DISABLED_TEXT;
                } else {
                    bg = highlight ? C_BTN_HOVER : C_BTN;
                }
                graphics.fill(x, y, x + w, y + h, C_INK);
                graphics.fill(x + 1, y + 1, x + w - 1, y + h - 1, bg);
                if (highlight) {
                    drawBorder(graphics, x, y, w, h, 0xFFE9DDFF);
                }
                drawCentered(graphics, font, label, x + w / 2, y + (h - 8) / 2, textColor);
            }
        }
    }

    /** 开关按钮文字颜色：开绿、关红；非开/关状态文字用常规色 */
    private static int toggleColor(Component label, boolean forceNormal) {
        if (forceNormal) {
            return C_TEXT;
        }
        String text = label.getString();
        String on = Component.translatable("config.maid_self_talk.screen.player_settings.on").getString();
        String off = Component.translatable("config.maid_self_talk.screen.player_settings.off").getString();
        if (text.equals(on)) {
            return C_GREEN;
        }
        if (text.equals(off)) {
            return C_RED;
        }
        return C_TEXT;
    }

    /** 三态/普通按钮的自定义文字颜色（不自动按开/关着色） */
    static void drawColoredButton(GuiGraphics graphics, Font font, int x, int y, int w, int h,
                                  Component label, int labelColor, boolean hovered, boolean focused, boolean enabled) {
        boolean highlight = enabled && (hovered || focused);
        int bg;
        int textColor = labelColor;
        if (!enabled) {
            bg = C_BTN_DISABLED;
            textColor = C_BTN_DISABLED_TEXT;
        } else {
            bg = highlight ? C_BTN_HOVER : C_BTN;
        }
        graphics.fill(x, y, x + w, y + h, C_INK);
        graphics.fill(x + 1, y + 1, x + w - 1, y + h - 1, bg);
        if (highlight) {
            drawBorder(graphics, x, y, w, h, 0xFFE9DDFF);
        } else if (enabled) {
            graphics.fill(x + 2, y + 2, x + w - 2, y + 3, 0x33FFFFFF);
        }
        drawCentered(graphics, font, label, x + w / 2, y + (h - 8) / 2, textColor);
    }

    static void drawNavButton(GuiGraphics graphics, Font font, int x, int y, int w, int h,
                              Component label, boolean focused, boolean hovered, boolean enabled,
                              boolean selected) {
        boolean highlight = enabled && (hovered || focused);
        if (selected) {
            graphics.fill(x, y, x + w, y + h, 0xFF343344);
            graphics.fill(x, y + 2, x + 2, y + h - 2, 0xFFD6BCFF);
        } else if (highlight) {
            graphics.fill(x, y, x + w, y + h, 0xFF736B91);
        }
        int textColor = !enabled ? C_BTN_DISABLED_TEXT : (selected || highlight ? 0xFFFFFFFF : 0xFFD2D0DF);
        String text = ellipsize(font, label.getString(), w - 4);
        graphics.drawString(font, text, x + (w - font.width(text)) / 2, y + (h - 8) / 2, textColor, true);
    }

    static void drawCentered(GuiGraphics graphics, Font font, Component label, int centerX, int y, int color) {
        String text = label.getString();
        graphics.drawString(font, text, centerX - font.width(text) / 2, y, color, true);
    }

    static void drawBorder(GuiGraphics graphics, int x, int y, int w, int h, int color) {
        graphics.fill(x, y, x + w, y + 1, color);
        graphics.fill(x, y + h - 1, x + w, y + h, color);
        graphics.fill(x, y, x + 1, y + h, color);
        graphics.fill(x + w - 1, y, x + w, y + h, color);
    }

    // ===== 勾选框 =====

    static void drawCheckbox(GuiGraphics graphics, Font font, int x, int y, boolean checked,
                             Component label, boolean hovered, boolean focused, boolean enabled, int labelColor) {
        int size = 11;
        int border = enabled ? (hovered || focused ? 0xFFF5EFFF : 0xFF9695A5) : 0xFF5B5B66;
        graphics.fill(x, y, x + size, y + size, C_INK);
        graphics.fill(x + 1, y + 1, x + size - 1, y + size - 1, 0xFF1A1924);
        graphics.fill(x + 1, y + 1, x + size - 1, y + 2, 0xFF0E0D17);
        drawBorder(graphics, x, y, size, size, border);
        if (checked) {
            drawIcon(graphics, Icon.CHECK, x + 1, y + 1, enabled ? C_GREEN : 0xFF93919F, false);
        }
        int color = !enabled ? 0xFFA5A3B5 : (hovered || focused ? C_HI : labelColor);
        graphics.drawString(font, label, x + size + 4, y + 2, color, true);
    }

    // ===== 图标与头像 =====

    enum Icon {
        PERSON, SERVER, CLOSE, OPTIONS, CHAT, PAIR, WORLD, BUBBLE, CLOCK, CHEST,
        PROMPT, BOOK, SLEEP, TOOL, LOCK, INFO, CHECK, RESET
    }

    private static final String[] PERSON_PIC = {
            "..####..", "..####..", "..####..", "........",
            ".######.", "########", "##....##", "........"
    };
    private static final String[] SERVER_PIC = {
            "########", "#.##..#.", "########", "........",
            "########", "#.##..#.", "########", "........"
    };
    private static final String[] CLOSE_PIC = {
            "##....##", ".##..##.", "..####..", "...##...",
            "..####..", ".##..##.", "##....##", "........"
    };
    private static final String[] OPTIONS_PIC = {
            ".#..#.#.", "########", ".#..#.#.", "........",
            "#.#..#.#", "########", "#.#..#.#", "........"
    };
    private static final String[] CHAT_PIC = {
            ".######.", "########", "########", "########",
            ".##.....", ".#......", "........", "........"
    };
    private static final String[] PAIR_PIC = {
            ".####...", "######..", "######..", ".##.....",
            "........", "..#####.", ".######.", ".#####.."
    };
    private static final String[] WORLD_PIC = {
            "..####..", ".#.##.#.", "##.##.##", "########",
            "########", "##.##.##", ".#.##.#.", "..####.."
    };
    private static final String[] BUBBLE_PIC = {
            ".######.", "########", "#.#.#.#.", "########",
            ".##.....", ".#......", "........", "........"
    };
    private static final String[] CLOCK_PIC = {
            "..####..", ".#....#.", "#..#...#", "#..#...#",
            "#..##..#", "#......#", ".#....#.", "..####.."
    };
    private static final String[] CHEST_PIC = {
            ".######.", "##.##.##", "########", "#..##..#",
            "#..##..#", "########", "........", "........"
    };
    private static final String[] PROMPT_PIC = {
            "......##", ".....###", "....###.", "...###..",
            "..###...", ".###....", ".##.....", "#......."
    };
    private static final String[] BOOK_PIC = {
            ".##..##.", "#..##..#", "#..##..#", "#..##..#",
            "#..##..#", "#..##..#", "#......#", ".##..##."
    };
    private static final String[] SLEEP_PIC = {
            "...###..", "..##....", ".##.....", ".##.....",
            ".##.....", ".##....#", "..##...#", "...####."
    };
    private static final String[] TOOL_PIC = {
            "....##..", "...#..#.", "...#..#.", "....##..",
            "...##...", "..##....", ".##.....", "##......"
    };
    private static final String[] LOCK_PIC = {
            "..####..", ".##..##.", ".##..##.", "########",
            "##.##.##", "##.##.##", "##.##.##", "########"
    };
    private static final String[] INFO_PIC = {
            "..####..", "....##..", "...##...", "..##....",
            "..##....", "........", "..##....", "........"
    };
    private static final String[] CHECK_PIC = {
            ".......#", "......##", ".....##.", "#...##..",
            "##.##...", ".###....", "..#.....", "........"
    };
    private static final String[] RESET_PIC = {
            "..####..", ".#....#.", "#...#..#", "#..##..#",
            "#...#..#", "#......#", ".#....#.", "..####.."
    };

    static String[] iconPattern(Icon icon) {
        return switch (icon) {
            case PERSON -> PERSON_PIC;
            case SERVER -> SERVER_PIC;
            case CLOSE -> CLOSE_PIC;
            case OPTIONS -> OPTIONS_PIC;
            case CHAT -> CHAT_PIC;
            case PAIR -> PAIR_PIC;
            case WORLD -> WORLD_PIC;
            case BUBBLE -> BUBBLE_PIC;
            case CLOCK -> CLOCK_PIC;
            case CHEST -> CHEST_PIC;
            case PROMPT -> PROMPT_PIC;
            case BOOK -> BOOK_PIC;
            case SLEEP -> SLEEP_PIC;
            case TOOL -> TOOL_PIC;
            case LOCK -> LOCK_PIC;
            case INFO -> INFO_PIC;
            case CHECK -> CHECK_PIC;
            case RESET -> RESET_PIC;
        };
    }

    static int iconColor(Icon icon) {
        return switch (icon) {
            case CHAT -> 0xFFA7E4B2;
            case PAIR -> 0xFFA1CAFA;
            case SLEEP -> 0xFFDDC1FF;
            case TOOL -> 0xFFF3C48E;
            case BUBBLE -> 0xFF9ADCE0;
            case BOOK -> 0xFFBFC3FF;
            case CHEST -> 0xFFF1C688;
            case PROMPT -> 0xFFB0DCED;
            case OPTIONS -> 0xFFD6C0FF;
            case WORLD -> 0xFFA3D7B4;
            case CLOCK -> 0xFFEBC87D;
            case PERSON -> 0xFFE0D8FF;
            case SERVER -> 0xFFD6C0FF;
            case LOCK -> 0xFFB7BACB;
            case INFO -> 0xFFB49BF6;
            case CHECK -> 0xFFABEFAC;
            case RESET -> 0xFFB7BACB;
            case CLOSE -> 0xFFF4F4FB;
        };
    }

    /** 本地 8×8 像素图标；指定 overrideColor 时覆盖原色（0 表示用原色） */
    static void drawIcon(GuiGraphics graphics, Icon icon, int x, int y, int overrideColor, boolean shadow) {
        int color = overrideColor != 0 ? overrideColor : iconColor(icon);
        String[] pattern = iconPattern(icon);
        for (int row = 0; row < pattern.length; row++) {
            String line = pattern[row];
            for (int col = 0; col < line.length(); col++) {
                if (line.charAt(col) == '#') {
                    graphics.fill(x + col, y + row, x + col + 1, y + row + 1, color);
                }
            }
        }
    }

    private static final String[] AVATAR_PIC = {
            "....kk.kk.kk....", "..kkwwkwwkwwkk..", ".kwwwwwwwwwwwwk.",
            ".kgggwwwwwwgggk.", "kwhhhgggggghhhwk", "khhlllhhhhlllhhk",
            "khhhhhhhlhhhhhhk", "khhhashhhaahhhhk", "khhasashasssahhk",
            "khsskksssskksshk", "khswpksssskpwshk", "khsbpassssapbshk",
            "khassssssssssahk", "kkhaassssssaahkk", ".rkkwggrrggwkkr.", "rr.kwwrrrrwwk.rr"
    };

    /** 像素头像：按 16×16 点阵绘制，scale 为每个像素占用的 GUI 单位 */
    static void drawAvatar(GuiGraphics graphics, int x, int y, int scale) {
        for (int row = 0; row < AVATAR_PIC.length; row++) {
            String line = AVATAR_PIC[row];
            for (int col = 0; col < line.length(); col++) {
                int color = dyeColor(line.charAt(col));
                if (color == 0) {
                    continue;
                }
                graphics.fill(x + col * scale, y + row * scale,
                        x + col * scale + scale, y + row * scale + scale, color);
            }
        }
    }

    private static int dyeColor(char c) {
        return switch (c) {
            case 'k' -> 0xFF15131F;
            case 'h' -> 0xFF393446;
            case 'l' -> 0xFF565171;
            case 's' -> 0xFFFFD5BA;
            case 'a' -> 0xFFE69F8A;
            case 'b' -> 0xFFEC7888;
            case 'w' -> 0xFFFFF9F2;
            case 'g' -> 0xFFB7C1DD;
            case 'p' -> 0xFF9F8BEF;
            case 'r' -> 0xFFC44964;
            default -> 0;
        };
    }

    // ===== 浮层提示 =====

    /**
     * 自绘 H 风格浮层提示：支持换行、样式颜色（金色警告）与屏幕边界内定位。
     * 返回是否实际绘制。
     */
    static boolean renderTooltip(GuiGraphics graphics, Font font, List<Component> lines,
                                 int screenWidth, int screenHeight, int mouseX, int mouseY) {
        if (lines == null || lines.isEmpty()) {
            return false;
        }
        int maxWidth = Math.min(TOOLTIP_MAX_WIDTH, Math.max(60, screenWidth - 16));
        List<FormattedCharSequence> sequences = new ArrayList<>();
        for (Component line : lines) {
            if (line == null) {
                continue;
            }
            List<FormattedCharSequence> split = font.split(line, maxWidth);
            if (split.isEmpty()) {
                sequences.add(FormattedCharSequence.EMPTY);
            } else {
                sequences.addAll(split);
            }
        }
        if (sequences.isEmpty()) {
            return false;
        }
        int textWidth = 0;
        for (FormattedCharSequence seq : sequences) {
            textWidth = Math.max(textWidth, font.width(seq));
        }
        int lineHeight = font.lineHeight + 1;
        int paddingX = 6;
        int paddingY = 5;
        int boxW = textWidth + paddingX * 2;
        int boxH = sequences.size() * lineHeight + paddingY * 2;
        int left = mouseX + 12 + boxW < screenWidth - 4 ? mouseX + 12 : Math.max(4, mouseX - 12 - boxW);
        int top = mouseY + 12 + boxH < screenHeight - 4 ? mouseY + 12 : Math.max(4, mouseY - 8 - boxH);
        left = Math.min(Math.max(4, left), Math.max(4, screenWidth - boxW - 4));
        top = Math.min(Math.max(4, top), Math.max(4, screenHeight - boxH - 4));

        // 提示与页面文字同层时会被带阴影偏移的正文挡住，整体抬到独立 Z 层后恢复
        graphics.pose().pushPose();
        graphics.pose().translate(0.0F, 0.0F, TOOLTIP_Z);
        graphics.fill(left - 1, top - 1, left + boxW + 1, top + boxH + 1, 0xFF0C0813);
        graphics.fill(left, top, left + boxW, top + boxH, C_TOOLTIP_BG);
        drawBorder(graphics, left, top, boxW, boxH, C_TOOLTIP_BORDER);
        int lineY = top + paddingY;
        for (FormattedCharSequence seq : sequences) {
            graphics.drawString(font, seq, left + paddingX, lineY, C_TOOLTIP_TEXT, true);
            lineY += lineHeight;
        }
        graphics.pose().popPose();
        return true;
    }

    static List<Component> tooltipLines(Component primary, Component... extra) {
        List<Component> lines = new ArrayList<>();
        if (primary != null) {
            lines.add(primary);
        }
        if (extra != null) {
            for (Component c : extra) {
                if (c != null) {
                    lines.add(c);
                }
            }
        }
        return lines;
    }
}
