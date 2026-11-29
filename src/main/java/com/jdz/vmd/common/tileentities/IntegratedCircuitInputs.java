package com.jdz.vmd.common.tileentities;

import java.util.List;

import net.minecraft.item.ItemStack;

import org.jetbrains.annotations.Nullable;

import gregtech.api.enums.ItemList;

/** 多方块机器共用的普通集成电路配置读取。 */
final class IntegratedCircuitInputs {

    private IntegratedCircuitInputs() {}

    /** 集成电路匹配口径单点定义：GT 的通配元数据、忽略 NBT 规则（数量为 0 的幽灵电路仍可匹配）。 */
    static boolean isIntegratedCircuit(@Nullable ItemStack stack) {
        return stack != null && ItemList.Circuit_Integrated.isStackEqual(stack, true, true);
    }

    /** 按非 null 输入列表的顺序，返回首个普通集成电路的配置；没有匹配项时为 0。 */
    static int readFirstConfig(List<ItemStack> inputs) {
        for (ItemStack stack : inputs) {
            if (isIntegratedCircuit(stack)) {
                return stack.getItemDamage();
            }
        }
        return 0;
    }
}
