package com.maidmod.selftalk.mixin;

import net.minecraft.client.gui.components.MultilineTextField;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 只读访问原版 {@code MultilineTextField.selectCursor}。
 * <p>
 * 用途：重建 Prompt 输入框时保留选区锚点与方向；主光标由公开的 {@code cursor()} 读取。
 */
@Mixin(value = MultilineTextField.class, remap = false)
public interface MultilineTextFieldAccessor {

    @Accessor(value = "selectCursor", remap = false)
    int maid_self_talk$selectCursor();
}
