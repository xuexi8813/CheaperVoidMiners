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
 * ME 输入总线在 GT 的 endRecipeProcessing 后即清空虚拟槽位，而 EX 完工时的产出循环仍需本批
 * 开工时的矿样输入做过滤匹配：在配方确认开工、槽位关闭前，把输入快照存入 miner 侧。
 * 开工判定看 mMaxProgresstime > 0 且结果成功——引擎推进只跟随 mMaxProgresstime，
 * endRecipeProcessing 的结果改写不影响本批照常运行，因此无需再等 checkRecipe 的最终返回值。
 */
@Mixin(value = MTEMultiBlockBase.class, remap = false)
public abstract class VMDEXRecipeStartMixin {

    /** Stores the recipe-window input snapshot on the miner while the ME input bus still exposes its virtual slots. */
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
