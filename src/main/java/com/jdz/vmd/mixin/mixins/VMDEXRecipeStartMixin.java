package com.jdz.vmd.mixin.mixins;

import java.util.ArrayList;

import net.minecraft.item.ItemStack;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.jdz.vmd.api.IVoidMinerOverride;
import com.jdz.vmd.common.tileentities.MTEVoidMinerEXBase;

import gregtech.api.metatileentity.implementations.MTEMultiBlockBase;

/**
 * ME 槽在 endRecipeProcessing 后即清空，完工产出循环仍需开工矿样；配方确认开工时把快照
 * 存入 miner 侧，窗口不清空。开工判定 mMaxProgresstime > 0 且结果成功，无需等最终返回值。
 */
@Mixin(value = MTEMultiBlockBase.class, remap = false)
public abstract class VMDEXRecipeStartMixin {

    /** Stores the recipe-start input snapshot on the miner while the ME bus still exposes its slots. */
    @Inject(
        method = "checkRecipe()Z",
        at = @At(
            value = "INVOKE",
            target = "Lgregtech/api/metatileentity/implementations/MTEMultiBlockBase;endRecipeProcessing()V"),
        require = 1,
        allow = 1,
        remap = false)
    private void vmd$snapshotExInputs(CallbackInfoReturnable<Boolean> cir) {
        if ((Object) this instanceof MTEVoidMinerEXBase<?>miner && this instanceof IVoidMinerOverride minerOverride
            && miner.mMaxProgresstime > 0
            && miner.getBaseMetaTileEntity()
                .isServerSide()
            && miner.getCheckRecipeResult()
                .wasSuccessful()) {
            final ArrayList<ItemStack> inputs = new ArrayList<>();
            for (ItemStack input : miner.getStoredInputs()) inputs.add(input.copy());
            minerOverride.vmd$beginExRecipeWindow(inputs);
        }
    }
}
