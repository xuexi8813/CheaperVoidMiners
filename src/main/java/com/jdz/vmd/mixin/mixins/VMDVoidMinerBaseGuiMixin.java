package com.jdz.vmd.mixin.mixins;

import java.lang.reflect.Method;

import net.minecraft.item.ItemStack;
import net.minecraft.util.StatCollector;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.cleanroommc.modularui.api.IPanelHandler;
import com.cleanroommc.modularui.api.drawable.IKey;
import com.cleanroommc.modularui.api.widget.IWidget;
import com.cleanroommc.modularui.screen.ModularPanel;
import com.cleanroommc.modularui.utils.Color;
import com.cleanroommc.modularui.value.sync.PanelSyncHandler;
import com.cleanroommc.modularui.value.sync.PanelSyncManager;
import com.cleanroommc.modularui.value.sync.StringSyncValue;
import com.cleanroommc.modularui.widgets.ButtonWidget;
import com.cleanroommc.modularui.widgets.ListWidget;
import com.cleanroommc.modularui.widgets.layout.Flow;
import com.jdz.vmd.api.IVoidMinerOverride;
import com.jdz.vmd.common.gui.ExVoidMinerFilterPanel;
import com.jdz.vmd.common.tileentities.MTEVoidMinerEXBase;

import bwcrossmod.galacticgreg.MTEVoidMinerBase;
import bwcrossmod.galacticgreg.VoidMinerUtility;
import gregtech.common.gui.modularui.multiblock.MTEVoidMinerBaseGui;
import gregtech.common.gui.modularui.multiblock.base.MTEMultiBlockBaseGui;
import gtneioreplugin.plugin.item.ItemDimensionDisplay;
import gtneioreplugin.util.DimensionHelper;

/**
 * 在虚空矿机终端显示维度覆写，并复用 GT 的过滤弹窗入口。普通机型保留旧刷新方式，EX 同步服务端矿表。
 * 独立版 vmtweak 存在时由 {@code VmdMixinPlugin} 让位，已取消的注入回调不重复处理。
 */
@SuppressWarnings("rawtypes")
@Mixin(value = MTEVoidMinerBaseGui.class, remap = false)
public abstract class VMDVoidMinerBaseGuiMixin extends MTEMultiBlockBaseGui<MTEVoidMinerBase> {

    /** 记录过滤面板构建与缓存清理错误。 */
    @Unique
    private static final Logger LOG = LogManager.getLogger("CheaperVoidMiners");

    @SuppressWarnings("DataFlowIssue")
    private VMDVoidMinerBaseGuiMixin() {
        super(null);
    }

    /** 上一次观测到的维度变化版本号，用于检测覆写是否变化。 */
    @Unique
    private int vmd$lastSeenVersion = -1;

    /** 过滤弹窗刷新状态机：0 监视变化、1 已发关闭待客户端往返、2 已丢弃缓存待重开。 */
    @Unique
    private int vmd$refreshState = 0;

    /** 在 GT 原生终端状态行下方追加维度覆写状态。 */
    @Override
    protected ListWidget<IWidget, ?> createTerminalTextWidget(PanelSyncManager syncManager, ModularPanel parent) {
        ListWidget<IWidget, ?> list = super.createTerminalTextWidget(syncManager, parent);

        MTEVoidMinerBase mb = this.multiblock;

        StringSyncValue overrideTextSyncer = new StringSyncValue(
            () -> ((IVoidMinerOverride) mb).vmd$getOverrideDisplayText());
        syncManager.syncValue("vmd$overrideText", overrideTextSyncer);

        StringSyncValue warningSyncer = new StringSyncValue(() -> ((IVoidMinerOverride) mb).vmd$getWarning());
        syncManager.syncValue("vmd$warning", warningSyncer);

        // 服务端只同步原始值：空串、带 ! 的警告键或维度缩写；由客户端按本地语言显示。
        list.child(IKey.dynamic(() -> {
            String raw = overrideTextSyncer.getValue();
            if (raw == null || raw.isEmpty()) return "";
            if (raw.startsWith("!")) {
                return StatCollector.translateToLocal(raw.substring(1));
            }
            String displayName;
            if ("EA".equals(raw)) {
                displayName = StatCollector.translateToLocal("vmd.gui.override.end_asteroids");
            } else {
                String internalName = DimensionHelper.ABBR_TO_INTERNAL.getOrDefault(raw, raw);
                displayName = DimensionHelper.getDimLocalizedName(internalName);
                if (displayName == null || displayName.isEmpty()) {
                    displayName = raw;
                }
            }
            return StatCollector.translateToLocal("vmd.gui.override.description") + displayName;
        })
            .color(Color.WHITE.main)
            .asWidget()
            .setEnabledIf(w -> {
                String raw = overrideTextSyncer.getValue();
                return raw != null && !raw.isEmpty();
            })
            .marginBottom(2)
            .widthRel(1));

        return list;
    }

    /** EX 齿轮不依赖本地矿表；仅改 GT 的按钮显示条件，不另注册面板或按钮。 */
    @ModifyArg(
        method = "createRightPanelGapRow",
        at = @At(
            value = "INVOKE",
            target = "Lcom/cleanroommc/modularui/widgets/layout/Flow;childIf(ZLjava/util/function/Supplier;)Lcom/cleanroommc/modularui/api/widget/IParentWidget;"),
        index = 0,
        require = 1,
        remap = false)
    private boolean vmd$showFilterGear(boolean hasDropMap) {
        return hasDropMap || multiblock instanceof MTEVoidMinerEXBase;
    }

    /** 主面板开启期间更新 EX 矿表（停机也刷）；普通机型保留关闭、丢弃缓存、重开流程。 */
    @Inject(method = "createRightPanelGapRow", at = @At("RETURN"), require = 1, remap = false)
    private void vmd$onCreateRightPanelGapRow(ModularPanel parent, PanelSyncManager syncManager,
        CallbackInfoReturnable<Flow> cir) {
        if (cir.isCancelled()) return;

        MTEVoidMinerBase mb = this.multiblock;

        if (mb instanceof MTEVoidMinerEXBase) {
            syncManager.onServerTick(((IVoidMinerOverride) mb)::vmd$refreshExFilter);
            return;
        }

        IPanelHandler filterPanel = syncManager.findPanelHandlerNullable("filter");
        if (filterPanel == null) return;

        vmd$lastSeenVersion = ((IVoidMinerOverride) mb).vmd$getDimChangeVersion();

        // 等客户端往返确认关闭后再丢弃缓存（避免 closeSubPanels NPE），下一 tick 重开。
        syncManager.onServerTick(() -> {
            switch (vmd$refreshState) {
                case 1: // CLOSING - 等待面板经客户端往返后完全关闭
                    if (!filterPanel.isPanelOpen()) {
                        vmd$forceDisposePanel((PanelSyncHandler) filterPanel);
                        vmd$refreshState = 2;
                    }
                    return;
                case 2: // DISPOSED - 以全新 UI 重开
                    filterPanel.openPanel();
                    ((PanelSyncHandler) filterPanel).syncToClient(PanelSyncHandler.SYNC_OPEN);
                    vmd$refreshState = 0;
                    return;
                default: // IDLE - 监视变化
                    break;
            }
            int currentVersion = ((IVoidMinerOverride) mb).vmd$getDimChangeVersion();
            if (currentVersion != vmd$lastSeenVersion) {
                vmd$lastSeenVersion = currentVersion;
                if (filterPanel.isPanelOpen()) {
                    // 发送关闭请求，客户端往返后服务端才见 isPanelOpen()==false
                    filterPanel.closePanel();
                    vmd$refreshState = 1;
                } else {
                    // 未打开：仅丢弃缓存，下次打开即为全新内容
                    vmd$forceDisposePanel((PanelSyncHandler) filterPanel);
                }
            }
        });
    }

    /** createFilterPopup HEAD 注入：客户端 MTE 的 dropMap 可能过期（calculateDropMap 只在服务端跑），先在此纠正。 */
    @Inject(method = "createFilterPopup", at = @At("HEAD"), require = 1, remap = false, cancellable = true)
    private void vmd$onCreateFilterPopup(PanelSyncManager syncManager, IPanelHandler panelHandler,
        CallbackInfoReturnable<ModularPanel> cir) {
        if (cir.isCancelled()) return;

        MTEVoidMinerBase mb = multiblock;
        if (mb instanceof MTEVoidMinerEXBase) {
            cir.setReturnValue(ExVoidMinerFilterPanel.create(syncManager, (IVoidMinerOverride) mb));
            return;
        }

        // 从覆写槽位解析矿表；数据异常仅记 DEBUG，走无矿表兜底面板。
        try {
            ItemStack slotStack = mb.mInventory[1];
            if (slotStack != null && slotStack.getItem() instanceof ItemDimensionDisplay) {
                String dimAbbr = ItemDimensionDisplay.getDimension(slotStack);
                if (dimAbbr != null && !"None".equals(dimAbbr)) {
                    String targetDimName = DimensionHelper.ABBR_TO_INTERNAL.get(dimAbbr);
                    if (targetDimName != null) {
                        VoidMinerUtility.DropMap resolvedMap = VoidMinerUtility.dropMapsByDimName.get(targetDimName);
                        if (resolvedMap != null) {
                            VoidMinerUtility.DropMap extraMap = VoidMinerUtility.extraDropsByDimName
                                .getOrDefault(targetDimName, new VoidMinerUtility.DropMap());
                            resolvedMap.isDistributionCached(extraMap);
                            mb.dropMap = resolvedMap;
                            mb.extraDropMap = extraMap;
                            if (resolvedMap.getOres() != null
                                && mb.selected.getSlots() < resolvedMap.getOres().length) {
                                mb.selected.setSize(resolvedMap.getOres().length);
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            LOG.debug("Failed to resolve override drop map from the controller slot", e);
        }

        // 兜底：矿表为 null 或无矿物时显示无矿物面板
        VoidMinerUtility.DropMap dm = mb.dropMap;
        if (dm == null) {
            cir.setReturnValue(vmd$emptyFilterPanel());
            return;
        }
        dm.isDistributionCached(mb.extraDropMap);
        if (dm.getOres() == null || dm.getOres().length == 0) {
            cir.setReturnValue(vmd$emptyFilterPanel());
            return;
        }
        int oreCount = dm.getOres().length;
        if (mb.selected.getSlots() < oreCount) {
            mb.selected.setSize(oreCount);
        }
    }

    /** MUI 2.3.92 无公开清理 API（deleteCachedPanel 服务端空操作），故反射私有 disposePanel 并通知客户端丢弃。 */
    @Unique
    private static void vmd$forceDisposePanel(PanelSyncHandler psh) {
        try {
            Method disposeMethod = PanelSyncHandler.class.getDeclaredMethod("disposePanel");
            disposeMethod.setAccessible(true);
            disposeMethod.invoke(psh);
            psh.sync(PanelSyncHandler.SYNC_DISPOSE);
        } catch (Exception e) {
            LOG.debug("Failed to dispose the cached filter panel", e);
        }
    }

    @Unique
    private ModularPanel vmd$emptyFilterPanel() {
        return new ModularPanel("gt:vm:filter").child(ButtonWidget.panelCloseButton())
            .child(
                IKey.lang("vmd.gui.filter.no_ores")
                    .color(Color.WHITE.main)
                    .asWidget()
                    .margin(8))
            .coverChildren();
    }
}
