package com.jdz.vmd.mixin.mixins;

import java.util.ArrayList;

import net.minecraft.item.ItemStack;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.jdz.vmd.api.IVoidMinerOverride;
import com.jdz.vmd.common.tileentities.MTEVoidMinerEXBase;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;

import gregtech.api.metatileentity.implementations.MTEMultiBlockBase;

/** Keeps the ME recipe-window inputs available until GT confirms the EX recipe has started. */
@Mixin(value = MTEMultiBlockBase.class, remap = false)
public abstract class VMDEXRecipeStartMixin {

    /** Copies the raw stacks while the ME input bus still exposes its virtual slots. */
    @Inject(
        method = "checkRecipe()Z",
        at = @At(
            value = "INVOKE",
            target = "Lgregtech/api/metatileentity/implementations/MTEMultiBlockBase;endRecipeProcessing()V"),
        require = 1,
        allow = 1,
        remap = false)
    private void vmd$snapshotExInputs(CallbackInfoReturnable<Boolean> cir,
        @Share("exInputs") LocalRef<ArrayList<ItemStack>> snapshot) {
        if ((Object) this instanceof MTEVoidMinerEXBase<?>miner && this instanceof IVoidMinerOverride
            && miner.mMaxProgresstime > 0
            && miner.getBaseMetaTileEntity()
                .isServerSide()
            && miner.getCheckRecipeResult()
                .wasSuccessful()) {
            final ArrayList<ItemStack> inputs = new ArrayList<>();
            for (ItemStack input : miner.getStoredInputs()) inputs.add(input.copy());
            snapshot.set(inputs);
        }
    }

    /** Consumes the per-invocation snapshot only if closing the window left a running recipe. */
    @Inject(method = "checkRecipe()Z", at = @At("RETURN"), require = 1, allow = 1, remap = false)
    private void vmd$planExOutputs(CallbackInfoReturnable<Boolean> cir,
        @Share("exInputs") LocalRef<ArrayList<ItemStack>> snapshot) {
        final ArrayList<ItemStack> inputs = snapshot.get();
        snapshot.set(null);
        if (cir.getReturnValueZ() && inputs != null
            && (Object) this instanceof MTEVoidMinerEXBase<?>miner
            && miner.mMaxProgresstime > 0
            && this instanceof IVoidMinerOverride minerOverride) {
            miner.sealOutputPlan(minerOverride, inputs);
        }
    }
}
