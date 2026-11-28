package com.jdz.vmd.api;

import java.util.ArrayList;

import net.minecraft.item.ItemStack;

import com.jdz.vmd.common.tileentities.ExVoidMinerFilter.Operation;
import com.jdz.vmd.common.tileentities.ExVoidMinerFilter.View;

/**
 * Void Miner 维度覆写能力的公开契约，由 {@code VMDVoidMinerBaseMixin} 注入
 * {@code bwcrossmod.galacticgreg.MTEVoidMinerBase} 后实现；mixin 运行时不可直接引用，
 * 以本接口作为 GUI mixin 与外部调用方的稳定入口。方法前缀统一为 vmd$。
 */
public interface IVoidMinerOverride {

    /** @return 当前警告消息（lang 键原文），无警告时为空字符串。 */
    String vmd$getWarning();

    /** @return 无覆写空串；成功为维度缩写；警告为带 {@code !} 前缀的 lang 键，本地化由客户端完成。 */
    String vmd$getOverrideDisplayText();

    /** @return 维度覆写每次变化时自增的单调计数器，供 GUI 检测变化并刷新过滤面板。 */
    int vmd$getDimChangeVersion();

    /** Refreshes the server's EX ore table while the controller is stopped or its filter is closed. */
    void vmd$refreshExFilter();

    /** Refreshes the EX view on the server and returns its rows, revision and current selection. */
    View vmd$getExFilterView();

    /** Applies an EX filter action only if its revision and row still identify the current server table. */
    void vmd$applyExFilterAction(long revision, int row, Operation operation);

    /** @return EX 过滤动作被拒绝时自增的会话级计数器（不持久化）；面板据此强制重推权威快照纠正乐观勾选。 */
    int vmd$getExFilterSyncEpoch();

    /**
     * 存下开工输入快照供完工过滤读取：ME 槽在 endRecipeProcessing 后即清空。窗口从开工持续到
     * 完工，期间不清空，由下一次成功开工覆盖。
     *
     * @param inputs 本批开工时输入总线的逐堆副本
     */
    void vmd$beginExRecipeWindow(ArrayList<ItemStack> inputs);
}
