package com.jdz.vmd.mixin.mixins;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.Stream;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.StatCollector;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.cleanroommc.modularui.utils.item.ItemStackHandler;
import com.jdz.vmd.api.IVoidMinerOverride;
import com.jdz.vmd.common.tileentities.ExVoidMinerFilter;
import com.jdz.vmd.common.tileentities.ExVoidMinerFilter.Operation;
import com.jdz.vmd.common.tileentities.ExVoidMinerFilter.View;
import com.jdz.vmd.common.tileentities.MTEVoidMinerEXBase;
import com.jdz.vmd.common.tileentities.VoidOreTableHelper;
import com.jdz.vmd.mixin.ExOverrideRefreshPolicy;
import com.jdz.vmd.mixin.ExOverrideRefreshPolicy.Action;

import bwcrossmod.galacticgreg.MTEVoidMinerBase;
import bwcrossmod.galacticgreg.VoidMinerUtility;
import bwcrossmod.galacticgreg.VoidMinerUtility.DropMap;
import galacticgreg.api.ModDimensionDef;
import galacticgreg.api.enums.DimensionDef;
import gregtech.api.interfaces.IOreMaterial;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.metatileentity.implementations.MTEEnhancedMultiBlockBase;
import gregtech.api.recipe.check.CheckRecipeResult;
import gregtech.api.util.GTUtility;
import gregtech.common.ores.OreManager;
import gtneioreplugin.plugin.item.ItemDimensionDisplay;
import gtneioreplugin.util.DimensionHelper;

/**
 * 控制器槽内的 GTNEI 维度显示方块可覆写矿表，即使机器位于没有矿表的私人维度。
 * 逻辑移植自 Void-Miner-Tweak-Mod；独立版 vmtweak 存在时由 {@code VmdMixinPlugin} 让位。
 */
@SuppressWarnings("rawtypes")
@Mixin(MTEVoidMinerBase.class)
public abstract class VMDVoidMinerBaseMixin extends MTEEnhancedMultiBlockBase implements IVoidMinerOverride {

    // region MTEVoidMinerBase 的 Shadow 字段

    @Shadow(remap = false)
    private float totalWeight;

    @Shadow(remap = false)
    public VoidMinerUtility.DropMap dropMap;

    @Shadow(remap = false)
    public VoidMinerUtility.DropMap extraDropMap;

    @Shadow(remap = false)
    private ModDimensionDef dimensionDef;

    @Shadow(remap = false)
    private boolean canVoidMine;

    @Shadow(remap = false)
    public ItemStackHandler selected;

    @Shadow(remap = false)
    public boolean blacklist;

    // endregion

    // region 维度覆写的独有状态

    /** 记录读取维度覆写槽的异常。 */
    @Unique
    private static final Logger VMD$LOG = LogManager.getLogger("CheaperVoidMiners");

    /** 覆写失败时在 GUI 显示的警告消息（lang 键原文）。 */
    @Unique
    private String vmd$warning = "";

    /** 上一次覆写的维度缩写（如 "Ow"、"Ne"）；"None" 表示无覆写。 */
    @Unique
    private String vmd$lastDimOverride = "None";

    /** 维度覆写每次变化时自增的单调计数器，供 GUI 检测变化刷新过滤面板。 */
    @Unique
    private int vmd$dimChangeVersion = 0;

    /** The EX table revision changes on every resolution, including removal or invalid markers. */
    @Unique
    private long vmd$exRevision;

    /** Indexes only the current server distribution; persisted selections stay in GT's selected handler. */
    @Unique
    private ExVoidMinerFilter vmd$exFilter;

    /** The current output batch's filter; EX projects the saved slots onto the current ore table. */
    @Unique
    private List<ItemStack> vmd$batchSelections;

    /** Whether the filter contains a selected stack; computed once for GT's empty-filter check. */
    @Unique
    private boolean vmd$batchSelectionEmpty;

    /**
     * 最后一次成功生效的 EX marker（null=从未成功或已确认移除覆写）。仅在解析成功或确认移除时更新；
     * 解析失败与槽位空窗期间保持原值，保证 GUI 覆写文本与真实状态一致。
     */
    @Unique
    private String vmd$exMarker;

    /** Session-only counter for rejected EX filter actions; drives a corrective snapshot push; not persisted. */
    @Unique
    private int vmd$exFilterSyncEpoch = 0;

    /** EX 过滤 View 缓存：指纹不变时复用同一 View，消除弹窗每 tick 调 getExFilterView 的构建分配。 */
    @Unique
    private View vmd$cachedExFilterView;

    /** 缓存构建时的 syncEpoch；revision 与 blacklist 已编码在 View 内，selected 以引用身份比对（EX 路径内容变更必换新引用）。 */
    @Unique
    private int vmd$cachedViewSyncEpoch;

    /** 缓存构建时的 selected 引用。 */
    @Unique
    private ItemStackHandler vmd$cachedViewSelected;

    /**
     * EX 空窗去抖与解析失败节流重试的状态机（见 {@link ExOverrideRefreshPolicy}）。实例级会话态，
     * 不持久化（重启后按 NBT 与槽位内容重建）；字段挂在 TE 实例上，机器实例之间互不共享。
     */
    @Unique
    private ExOverrideRefreshPolicy vmd$refreshPolicy = new ExOverrideRefreshPolicy();

    // endregion

    protected VMDVoidMinerBaseMixin(String aName) {
        super(aName);
    }

    // region calculateDropMap 覆写

    /** 首 tick 重算矿表防私人维度空表 NPE；远程客户端也须在此幂等追加贫矿（先于取消检查）。 */
    @Inject(method = "onFirstTick", at = @At("HEAD"), require = 1, remap = false, cancellable = true)
    private void vmd$onFirstTick(IGregTechTileEntity aBaseMetaTileEntity, CallbackInfo ci) {
        VoidOreTableHelper.appendPoorOresToVoidMinerDropMaps();
        if (ci.isCancelled()) return;
        ci.cancel();
        super.onFirstTick(aBaseMetaTileEntity);
        vmd$recalculateDropMap();
        // 只有普通 GT 面板仍将 selected 当作按行槽位。
        if (!vmd$isEx()) vmd$resizeSelected();
    }

    /** 替换原 calculateDropMap，支持槽位维度方块覆写目标矿表。 */
    @Inject(method = "calculateDropMap", at = @At("HEAD"), require = 1, remap = false, cancellable = true)
    private void vmd$onCalculateDropMap(CallbackInfo ci) {
        if (ci.isCancelled()) return;
        ci.cancel();
        vmd$recalculateDropMap();
    }

    @Unique
    private void vmd$recalculateDropMap() {
        if (vmd$isEx()) {
            if (getBaseMetaTileEntity().isServerSide()) vmd$resolveExDropMap(vmd$readExMarker());
            return;
        }
        this.dropMap = null;
        this.extraDropMap = null;
        this.totalWeight = 0;
        this.canVoidMine = false;
        this.vmd$warning = "";

        if (getBaseMetaTileEntity() != null) {
            this.dimensionDef = DimensionDef.getDefForWorld(getBaseMetaTileEntity().getWorld());
        }

        String overrideAbbr = vmd$readOverrideSlot();
        boolean hasOverride = !"None".equals(overrideAbbr);

        if (hasOverride) {
            String targetDimName = DimensionHelper.ABBR_TO_INTERNAL.get(overrideAbbr);
            if (targetDimName != null && VoidMinerUtility.dropMapsByDimName.containsKey(targetDimName)) {
                this.canVoidMine = true;
                this.dropMap = VoidMinerUtility.dropMapsByDimName.get(targetDimName);
                this.extraDropMap = VoidMinerUtility.extraDropsByDimName
                    .getOrDefault(targetDimName, new VoidMinerUtility.DropMap());
                this.dropMap.isDistributionCached(this.extraDropMap);
                this.totalWeight = dropMap.getTotalWeight() + extraDropMap.getTotalWeight();
                vmd$resizeSelected();
                return;
            }
            // 覆写已尝试但目标维度无矿表数据
            this.vmd$warning = StatCollector.translateToLocal("vmd.gui.override.error");
        }

        if (this.dimensionDef == null || !this.dimensionDef.canBeVoidMined()) {
            // GalacticGreg 未注册的私人维度：放置空矿表，保证 GUI 中过滤齿轮按钮仍然可见。
            this.dropMap = new VoidMinerUtility.DropMap();
            this.extraDropMap = new VoidMinerUtility.DropMap();
            vmd$resizeSelected();
            return;
        }

        this.canVoidMine = true;
        String actualDimName = this.dimensionDef.getDimensionName();
        this.dropMap = VoidMinerUtility.dropMapsByDimName.getOrDefault(actualDimName, new VoidMinerUtility.DropMap());
        this.extraDropMap = VoidMinerUtility.extraDropsByDimName
            .getOrDefault(actualDimName, new VoidMinerUtility.DropMap());
        this.dropMap.isDistributionCached(this.extraDropMap);
        this.totalWeight = dropMap.getTotalWeight() + extraDropMap.getTotalWeight();

        if (hasOverride) {
            if (this.totalWeight > 0) {
                this.vmd$warning = StatCollector.translateToLocal("vmd.gui.override.failed");
            } else {
                this.vmd$warning = StatCollector.translateToLocal("vmd.gui.override.error");
            }
        }
        vmd$resizeSelected();
    }

    /** Whether this machine uses the EX-only, server-owned ore filter. */
    @Unique
    private boolean vmd$isEx() {
        return (Object) this instanceof MTEVoidMinerEXBase;
    }

    /** Separates an absent override from an invalid marker so both transitions invalidate stale UI actions. */
    @Unique
    private String vmd$readExMarker() {
        ItemStack slot = getControllerSlot();
        if (slot == null || !(slot.getItem() instanceof ItemDimensionDisplay)) return null;
        try {
            String marker = ItemDimensionDisplay.getDimension(slot);
            return marker == null ? "" : marker;
        } catch (RuntimeException e) {
            VMD$LOG.warn("Failed to read the EX dimension override marker", e);
            return "";
        }
    }

    /** Resolves the map used by GT output; the EX panel never consults a client's independent drop maps. */
    @Unique
    private void vmd$resolveExDropMap(String marker) {
        dimensionDef = DimensionDef.getDefForWorld(getBaseMetaTileEntity().getWorld());
        final long nowTick = getBaseMetaTileEntity().getWorld()
            .getTotalWorldTime();
        String target = marker == null ? null : DimensionHelper.ABBR_TO_INTERNAL.get(marker);
        if (target != null && vmd$tryApplyExDropMap(target)) {
            canVoidMine = true;
            vmd$exMarker = marker;
            vmd$lastDimOverride = marker;
            vmd$warning = "";
            vmd$exFilter = new ExVoidMinerFilter(++vmd$exRevision, dropMap.getOres());
            vmd$refreshPolicy.onResolveResult(marker, true, nowTick);
            return;
        }
        if (marker != null && vmd$exFilter != null) {
            // 解析失败但已有旧表：整体保留旧表与 revision，不静默换表；同时进入节流重试态——
            // 不再写 vmd$exMarker（旧实现失败即记录 marker，导致本会话永不重试而锁死），同一
            // marker 每 ExOverrideRefreshPolicy.RETRY_INTERVAL_TICKS 重试一次；连续 MAX_RESOLVE_
            // FAILURES 次失败后 GIVE_UP 静默（矿表为启动期静态数据，配置性缺失重试必然失败）。
            String reason = target == null ? "unknown override abbreviation" : "empty or weightless distribution";
            GTUtility.ItemId[] keptOres = dropMap == null ? null : dropMap.getOres();
            // 先反馈结果取计数，再打日志：本条即该次失败的进度记录，达上限的那条同时是停止自动重试的总结。
            final int failedCount = vmd$refreshPolicy.onResolveResult(marker, false, nowTick);
            final String retryStatus = failedCount >= ExOverrideRefreshPolicy.MAX_RESOLVE_FAILURES
                ? failedCount + "/"
                    + ExOverrideRefreshPolicy.MAX_RESOLVE_FAILURES
                    + " - limit reached, automatic retry stopped until the marker changes"
                : failedCount + "/" + ExOverrideRefreshPolicy.MAX_RESOLVE_FAILURES;
            VMD$LOG.debug(
                "EX override '{}' failed to resolve ({}); keeping table '{}' with {} rows at revision {}, retry {}",
                marker,
                reason,
                vmd$lastDimOverride,
                keptOres == null ? 0 : keptOres.length,
                vmd$exRevision,
                retryStatus);
            return;
        }
        // 到达此分支仅两种情况：
        // 1. marker == null 且空窗去抖期满（vmd$readExMarker 连续 NULL_MARKER_DEBOUNCE_TICKS 为 null）：
        // 确认移除覆写，仅此时才更新镜像状态（exMarker/lastDimOverride/warning）。
        // 2. exFilter == null 的首次构建失败：保持加载时的镜像状态原值不变（失败期间镜像不更新），
        // 并进入节流重试态；exFilter 仍建为实际维度表/空表，保证 GUI 齿轮与过滤弹窗可用。
        dropMap = null;
        extraDropMap = null;
        totalWeight = 0;
        boolean canMineActualDimension = dimensionDef != null && dimensionDef.canBeVoidMined();
        canVoidMine = canMineActualDimension;
        if (canMineActualDimension) vmd$tryApplyExDropMap(dimensionDef.getDimensionName());

        if (marker == null) {
            vmd$exMarker = null;
            vmd$lastDimOverride = "None";
            vmd$warning = "";
        }
        vmd$exFilter = new ExVoidMinerFilter(++vmd$exRevision, dropMap == null ? null : dropMap.getOres());
        vmd$refreshPolicy.onResolveResult(marker, false, nowTick);
    }

    /** Applies a mineable distribution; an extra-only dimension uses a local base without registering it in GT. */
    @Unique
    private boolean vmd$tryApplyExDropMap(String dimensionName) {
        DropMap base = VoidMinerUtility.dropMapsByDimName.get(dimensionName);
        DropMap extra = VoidMinerUtility.extraDropsByDimName.get(dimensionName);
        if (base == null) {
            if (extra == null) return false;
            base = new DropMap();
        }
        base.isDistributionCached(extra);
        GTUtility.ItemId[] ores = base.getOres();
        float weight = base.getTotalWeight();
        if (ores == null || ores.length == 0 || !(weight > 0)) return false;

        dropMap = base;
        extraDropMap = extra;
        totalWeight = weight;
        return true;
    }

    /**
     * Updates on initial use or controller-slot change even when checkProcessing is not running.
     * 换表决策（空窗去抖/失败节流/稳态幂等）全部交给 {@link ExOverrideRefreshPolicy}；此处只负责
     * 读取 marker 与执行 RESOLVE 动作。
     */
    @Unique
    private void vmd$refreshExDropMap() {
        String marker = vmd$readExMarker();
        final long nowTick = getBaseMetaTileEntity().getWorld()
            .getTotalWorldTime();
        if (vmd$refreshPolicy.onRefresh(vmd$exFilter == null, vmd$exMarker, marker, nowTick) == Action.RESOLVE) {
            vmd$resolveExDropMap(marker);
        }
    }

    /** 读取控制器槽位中维度方块的维度缩写；变化时更新 {@link #vmd$lastDimOverride} 并清零 totalWeight。 */
    @Unique
    private String vmd$readOverrideSlot() {
        String dimAbbr;
        try {
            dimAbbr = Optional.ofNullable(getControllerSlot())
                .filter(s -> s.getItem() instanceof ItemDimensionDisplay)
                .map(ItemDimensionDisplay::getDimension)
                .orElse("None");
        } catch (RuntimeException e) {
            // 读取失败视为无覆写（vmtweak 回退语义），记 WARN 不中断。
            VMD$LOG.warn("Failed to read the dimension override slot, falling back to no override", e);
            dimAbbr = "None";
        }

        if (!Objects.equals(dimAbbr, vmd$lastDimOverride)) {
            vmd$lastDimOverride = dimAbbr;
            this.totalWeight = 0;
        }
        return dimAbbr;
    }

    /** 过滤槽容量不小于当前矿表矿物数，只扩不缩，避免缓存 GUI 控件下标越界。 */
    @Unique
    private void vmd$resizeSelected() {
        if (this.dropMap == null) return;
        GTUtility.ItemId[] ores = this.dropMap.getOres();
        if (ores == null) return;
        int oreCount = ores.length;
        if (this.selected.getSlots() < oreCount) {
            this.selected.setSize(oreCount);
        }
    }

    // endregion

    // region NBT 持久化

    @Inject(method = "saveNBTData", at = @At("HEAD"), require = 1, remap = false)
    private void vmd$onSaveNBT(NBTTagCompound aNBT, CallbackInfo ci) {
        if (ci.isCancelled()) return;
        aNBT.setString("vmd$lastDimOverride", this.vmd$lastDimOverride);
    }

    @Inject(method = "loadNBTData", at = @At("HEAD"), require = 1, remap = false)
    private void vmd$onLoadNBT(NBTTagCompound aNBT, CallbackInfo ci) {
        if (ci.isCancelled()) return;
        this.vmd$exFilter = null;
        this.vmd$lastDimOverride = aNBT.getString("vmd$lastDimOverride");
        if (this.vmd$lastDimOverride.isEmpty() && aNBT.hasKey("vmtweak$lastDimOverride")) {
            // 用户此前安装过独立版 vmtweak：新键缺失时回退读旧键，存档平滑迁移。
            this.vmd$lastDimOverride = aNBT.getString("vmtweak$lastDimOverride");
        }
        if (this.vmd$lastDimOverride.isEmpty()) {
            this.vmd$lastDimOverride = "None";
        }
    }

    // endregion

    // region 处理周期：检测槽位变化

    @Inject(method = "checkProcessing", at = @At("HEAD"), require = 1, remap = false)
    private void vmd$onCheckProcessing(CallbackInfoReturnable<CheckRecipeResult> cir) {
        if (cir.isCancelled()) return;
        if (vmd$isEx()) {
            vmd$refreshExDropMap();
            return;
        }
        String prev = vmd$lastDimOverride;
        vmd$readOverrideSlot();
        if (!Objects.equals(prev, vmd$lastDimOverride)) {
            vmd$dimChangeVersion++;
            vmd$recalculateDropMap();
        }
    }

    // endregion

    // region 产出筛选与 EX 开工输入快照

    /** EX 的开工输入快照（ME 矿样）：完工交付的 handleOutputs 经 Redirect 读取，代替已被 GT 清空的实时输入。 */
    @Unique
    private ArrayList<ItemStack> vmd$exRecipeInputs;

    /** Feeds handleOutputs with the recipe-start snapshot; ME slots are already empty at completion. */
    @Redirect(
        method = "handleOutputs",
        at = @At(
            value = "INVOKE",
            target = "Lbwcrossmod/galacticgreg/MTEVoidMinerBase;getStoredInputs()Ljava/util/ArrayList;"),
        require = 1,
        allow = 1,
        remap = false)
    private ArrayList<ItemStack> vmd$readOutputInputs(MTEVoidMinerBase<?> miner) {
        return vmd$exRecipeInputs != null ? vmd$exRecipeInputs : miner.getStoredInputs();
    }

    /** Delegates to GT's existing matcher, including its material extension, for non-EX machines. */
    @Shadow(remap = false)
    private static boolean contains(List<ItemStack> list, ItemStack stack) {
        throw new AssertionError();
    }

    /** Uses the EX key for both selected stacks and input ores without entering GT's wider matcher. */
    @Redirect(
        method = "handleOutputs",
        at = @At(
            value = "INVOKE",
            target = "Lbwcrossmod/galacticgreg/MTEVoidMinerBase;contains(Ljava/util/List;Lnet/minecraft/item/ItemStack;)Z"),
        require = 2,
        allow = 2,
        remap = false)
    private boolean vmd$matchesOutputFilter(List<ItemStack> list, ItemStack stack) {
        return vmd$isEx() ? ExVoidMinerFilter.matchesOutput(list, stack) : contains(list, stack);
    }

    /** Includes small/poor ore blocks missing from the item ore dictionary on the EX input path only. */
    @Redirect(
        method = "handleOutputs",
        at = @At(
            value = "INVOKE",
            target = "Ljava/util/stream/Stream;filter(Ljava/util/function/Predicate;)Ljava/util/stream/Stream;"),
        require = 1,
        allow = 1,
        remap = false)
    private Stream<ItemStack> vmd$filterInputOres(Stream<ItemStack> inputs, Predicate<ItemStack> isOre) {
        return inputs.filter(vmd$isEx() ? isOre.or(ExVoidMinerFilter::isSmallOre) : isOre);
    }

    /** Captures the selection for both GT checks; MUI2 2.3.92 exposes only the slot API. */
    @Inject(method = "handleOutputs", at = @At("HEAD"), require = 1, remap = false)
    private void vmd$beginOutput(CallbackInfo ci) {
        if (vmd$isEx()) {
            vmd$batchSelections = vmd$exFilter.effectiveSelections(selected);
        } else {
            vmd$batchSelections = new ArrayList<>();
            for (int slot = 0; slot < selected.getSlots(); slot++) {
                ItemStack stack = selected.getStackInSlot(slot);
                if (stack != null) vmd$batchSelections.add(stack);
            }
        }
        vmd$batchSelectionEmpty = vmd$batchSelections.isEmpty();
    }

    @Redirect(
        method = "handleOutputs",
        at = @At(
            value = "INVOKE",
            target = "Lcom/cleanroommc/modularui/utils/item/ItemStackHandler;getStacks()Ljava/util/List;"),
        require = 1,
        remap = false)
    private List<ItemStack> vmd$effectiveOutputSelections(ItemStackHandler handler) {
        return vmd$batchSelections;
    }

    @Inject(method = "isSelectedEmpty", at = @At("HEAD"), require = 1, remap = false, cancellable = true)
    private void vmd$isOutputSelectionEmpty(CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(vmd$batchSelectionEmpty);
    }

    @Inject(method = "handleOutputs", at = @At("RETURN"), require = 1, remap = false)
    private void vmd$endOutput(CallbackInfo ci) {
        vmd$batchSelections = null;
    }

    /** 非 EX 路径保留同材料的围岩和大小矿宽匹配；未匹配时仍走 GT 原版比较。 */
    @Inject(method = "contains", at = @At("HEAD"), require = 1, remap = false, cancellable = true)
    private static void vmd$onContains(List<ItemStack> list, ItemStack stack, CallbackInfoReturnable<Boolean> cir) {
        if (cir.isCancelled()) return;
        if (vmd$matchesByMaterial(list, stack)) cir.setReturnValue(true);
    }

    /** 逐条比对列表与目标方块的矿物材料，任一条目与目标同材料即命中。 */
    @Unique
    private static boolean vmd$matchesByMaterial(List<ItemStack> list, ItemStack stack) {
        if (list == null || list.isEmpty() || stack == null) return false;
        final IOreMaterial material = OreManager.getMaterial(stack);
        if (material == null) return false;
        for (ItemStack cursor : list) {
            if (cursor == null) continue;
            if (OreManager.getMaterial(cursor) == material) return true;
        }
        return false;
    }

    // endregion

    // region IVoidMinerOverride 接口实现

    @Unique
    @Override
    public void vmd$beginExRecipeWindow(ArrayList<ItemStack> inputs) {
        if (vmd$isEx() && getBaseMetaTileEntity().isServerSide()) vmd$exRecipeInputs = inputs;
    }

    @Unique
    @Override
    public void vmd$refreshExFilter() {
        if (vmd$isEx() && getBaseMetaTileEntity().isServerSide()) vmd$refreshExDropMap();
    }

    @Unique
    @Override
    public View vmd$getExFilterView() {
        if (!vmd$isEx() || !getBaseMetaTileEntity().isServerSide()) return View.EMPTY;
        vmd$refreshExDropMap();
        if (vmd$cachedExFilterView != null && vmd$cachedViewSyncEpoch == vmd$exFilterSyncEpoch
            && vmd$cachedViewSelected == selected
            && vmd$cachedExFilterView.revision == vmd$exRevision
            && vmd$cachedExFilterView.blacklist == blacklist) {
            return vmd$cachedExFilterView;
        }
        vmd$cachedExFilterView = vmd$exFilter.view(selected, blacklist);
        vmd$cachedViewSyncEpoch = vmd$exFilterSyncEpoch;
        vmd$cachedViewSelected = selected;
        return vmd$cachedExFilterView;
    }

    /** 数据棒粘贴经 deserializeNBT 原地改写 selected 内容（引用不变），使 View 缓存失效。 */
    @Inject(method = "pasteCopiedData", at = @At("RETURN"), require = 1, remap = false)
    private void vmd$invalidateExFilterViewCache(EntityPlayer player, NBTTagCompound nbt,
        CallbackInfoReturnable<Boolean> cir) {
        vmd$cachedExFilterView = null;
    }

    @Unique
    @Override
    public void vmd$applyExFilterAction(long revision, int row, Operation operation) {
        if (!vmd$isEx() || !getBaseMetaTileEntity().isServerSide()) return;
        vmd$refreshExDropMap();
        if (!vmd$exFilter.accepts(revision, row, operation)) {
            // 请求被拒：自增纪元促面板重推权威快照，纠正客户端乐观勾选。
            VMD$LOG.debug(
                "Rejected EX filter action: expected revision {}, actual revision {}, row {}, operation {}",
                revision,
                vmd$exRevision,
                row,
                operation);
            vmd$exFilterSyncEpoch++;
            return;
        }
        if (operation == Operation.WHITELIST || operation == Operation.BLACKLIST) {
            boolean nextMode = operation == Operation.BLACKLIST;
            if (blacklist == nextMode) return;
            blacklist = nextMode;
        } else {
            ItemStackHandler nextSelection = vmd$exFilter.edit(selected, revision, row, operation);
            if (nextSelection == selected) return;
            selected = nextSelection;
        }
        markDirty();
    }

    @Unique
    @Override
    public int vmd$getExFilterSyncEpoch() {
        return vmd$exFilterSyncEpoch;
    }

    @Unique
    @Override
    public int vmd$getDimChangeVersion() {
        return vmd$dimChangeVersion;
    }

    /** @return 当前警告消息（lang 键原文），无警告时为空字符串。 */
    @Unique
    @Override
    public String vmd$getWarning() {
        return vmd$warning;
    }

    /** @return 无覆写空串；成功为维度缩写；警告为带 {@code !} 前缀的 lang 键，本地化由客户端完成。 */
    @Unique
    @Override
    public String vmd$getOverrideDisplayText() {
        if (vmd$isEx() && !vmd$warning.isEmpty()) return "!" + vmd$warning;
        if ("None".equals(vmd$lastDimOverride)) {
            return "";
        }
        if (!vmd$warning.isEmpty() && (this.dropMap == null || this.dropMap.getTotalWeight() <= 0)) {
            return "!" + vmd$warning;
        }
        return vmd$lastDimOverride;
    }

    // endregion
}
