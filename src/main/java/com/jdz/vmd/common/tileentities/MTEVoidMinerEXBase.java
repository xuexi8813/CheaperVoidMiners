package com.jdz.vmd.common.tileentities;

import static com.gtnewhorizon.structurelib.structure.StructureUtility.ofBlock;
import static com.gtnewhorizon.structurelib.structure.StructureUtility.transpose;
import static gregtech.api.enums.GTValues.VN;
import static gregtech.api.enums.HatchElement.*;
import static gregtech.api.util.GTStructureUtility.buildHatchAdder;
import static gregtech.api.util.GTStructureUtility.ofFrame;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.util.StatCollector;

import com.google.common.collect.Iterables;
import com.gtnewhorizon.structurelib.structure.IStructureDefinition;
import com.gtnewhorizon.structurelib.structure.ISurvivalBuildEnvironment;
import com.gtnewhorizon.structurelib.structure.StructureDefinition;

import bwcrossmod.galacticgreg.MTEVoidMinerBase;
import gregtech.api.enums.GTValues;
import gregtech.api.enums.ItemList;
import gregtech.api.enums.Materials;
import gregtech.api.enums.OrePrefixes;
import gregtech.api.enums.VoltageIndex;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.structure.error.StructureError;
import gregtech.api.structure.error.StructureErrors;
import gregtech.api.util.ExoticEnergyInputHelper;
import gregtech.api.util.GTOreDictUnificator;
import gregtech.api.util.MultiblockTooltipBuilder;

/**
 * EX 虚空采矿机基类：开工快照 ME 矿样供完工过滤匹配，产出完工时经 handleOutputs 逐堆
 * addOutputPartial 交付并叠倍率，不经 GT 的 mOutputItems，终端不显示产物行。
 */
public abstract class MTEVoidMinerEXBase<T extends MTEVoidMinerEXBase<T>> extends MTEVoidMinerBase<T> {

    /** 惰性气体供给速率 L/s，复刻父类私有常量（不可直接访问）。 */
    private static final int NOBLE_GAS_SUPPLY_RATE_PER_SECOND = 2;

    /** EX 固定产量倍率，乘在父类已计入档位与气体加成的堆叠量上。 */
    private static final int OUTPUT_ENHANCEMENT_FACTOR = 24;

    /** 完整产量倍率：EX ×24 × 机器升级 × 电压项，超 long 饱和，最终由 {@link #applyOutputYield} 按 int 截断。 */
    private long getTotalYieldFactor() {
        final long base = (long) OUTPUT_ENHANCEMENT_FACTOR * getMachineUpgradeFactor();
        final long voltage = getVoltageYieldFactor();
        if (base > Long.MAX_VALUE / voltage) return Long.MAX_VALUE;
        return base * voltage;
    }

    /** 机器升级项：每档 EX ×64；32^rung 抵消上游 TIER_MULTIPLIER 每档 ×2，rung ≤ 7 位移 long 安全。 */
    private long getMachineUpgradeFactor() {
        final int rung = (getMinTier() - 1) / 2;
        return 1L << (5 * rung);
    }

    public MTEVoidMinerEXBase(int aID, String aName, String aNameRegional, int multiplier) {
        super(aID, aName, aNameRegional, multiplier);
    }

    public MTEVoidMinerEXBase(String aName, int tier) {
        super(aName, tier);
        casingTextureIndex = getControllerTextureIndex();
    }

    abstract public Materials getMaterials();

    abstract public ItemList getItemList();

    /** 结构定义按具体类仅构建一次并缓存（GT5u MTEDrillerBase 约定）；蓝图投影仪等外部调用方会高频读取。 */
    private static final Map<Class<?>, IStructureDefinition<?>> STRUCTURE_DEFINITIONS = new ConcurrentHashMap<>();

    @Override
    public IStructureDefinition<T> getStructureDefinition() {
        return cachedStructureDefinition();
    }

    @SuppressWarnings("unchecked")
    private IStructureDefinition<T> cachedStructureDefinition() {
        return (IStructureDefinition<T>) STRUCTURE_DEFINITIONS
            .computeIfAbsent(getClass(), k -> buildBaseStructureDefinition((Class<T>) k));
    }

    private IStructureDefinition<T> buildBaseStructureDefinition(Class<T> clazz) {
        return StructureDefinition.<T>builder()
            .addShape(
                "main",
                transpose(
                    new String[][] { { "   ", " G ", "   " }, { "   ", " G ", "   " }, { "   ", " G ", "   " },
                        { " G ", "GFG", " G " }, { " G ", "GFG", " G " }, { " G ", "GFG", " G " },
                        { "H~H", "HHH", "HHH" } }))
            .addElement(
                'F',
                ofBlock(
                    getItemList().getBlock(),
                    getItemList().get(0)
                        .getItemDamage()))
            .addElement('G', ofFrame(getMaterials()))
            .addElement(
                'H',
                // Energy.or(ExoticEnergy)：多安/无线/激光隧道仓统一收进 mExoticEnergyHatches（GT 多能量形态写法）。
                buildHatchAdder(clazz).atLeast(InputHatch, OutputBus, InputBus, Maintenance, Energy.or(ExoticEnergy))
                    .hint(1)
                    .casingIndex(getControllerTextureIndex())
                    .buildAndChain(
                        getItemList().getBlock(),
                        getItemList().get(0)
                            .getItemDamage()))
            .build();
    }

    /** 工具提示文案走 vmd.ex.* lang 键双语；动态数值由 translateToLocalFormatted 注入。 */
    @Override
    protected MultiblockTooltipBuilder createTooltip() {
        final MultiblockTooltipBuilder tt = new MultiblockTooltipBuilder();
        tt.addMachineType(StatCollector.translateToLocal("vmd.ex.machine_type"))
            .addInfo(StatCollector.translateToLocalFormatted("vmd.ex.eu", VN[this.getMinTier()]))
            .addSupportMultiAmp()
            .addInfo(StatCollector.translateToLocalFormatted("vmd.ex.gas.intro", NOBLE_GAS_SUPPLY_RATE_PER_SECOND))
            .addInfo(
                createGasString(EnumChatFormatting.LIGHT_PURPLE, StatCollector.translateToLocal("vmd.ex.gas.neon"), 4))
            .addInfo(createGasString(EnumChatFormatting.AQUA, StatCollector.translateToLocal("vmd.ex.gas.krypton"), 8))
            .addInfo(
                createGasString(EnumChatFormatting.DARK_AQUA, StatCollector.translateToLocal("vmd.ex.gas.xenon"), 16))
            .addInfo(
                createGasString(EnumChatFormatting.BLUE, StatCollector.translateToLocal("vmd.ex.gas.oganesson"), 64))
            .addInfo(
                StatCollector
                    .translateToLocalFormatted("vmd.ex.output", 48L * this.TIER_MULTIPLIER * getMachineUpgradeFactor()))
            .addInfo(StatCollector.translateToLocal("vmd.ex.output.voltage"))
            .addInfo(StatCollector.translateToLocal("vmd.ex.whitelist.item"))
            .addInfo(StatCollector.translateToLocal("vmd.ex.whitelist.toggle"))
            .addInfo(StatCollector.translateToLocal("vmd.ex.blacklist.warn"))
            .beginStructureBlock(3, 7, 3, false)
            .addStructureInfo(
                StatCollector.translateToLocalFormatted(
                    "vmd.ex.structure.casing",
                    GTOreDictUnificator.get(OrePrefixes.itemCasing, getMaterials(), 1)
                        .getDisplayName()))
            .addStructureInfo(
                StatCollector.translateToLocalFormatted(
                    "vmd.ex.structure.frame",
                    GTOreDictUnificator.get(OrePrefixes.frameGt, getMaterials(), 1)
                        .getDisplayName()))
            .addEnergyHatch(
                "1+",
                StatCollector.translateToLocalFormatted("vmd.ex.structure.energy_hatch", VN[this.getMinTier()]),
                1)
            .addMaintenanceHatch("1", StatCollector.translateToLocal("vmd.ex.structure.maintenance_hatch"), 1)
            .addInputBus("0-1", StatCollector.translateToLocal("vmd.ex.structure.input_bus"), 1)
            .addInputHatch("0-1", StatCollector.translateToLocal("vmd.ex.structure.input_hatch"), 1)
            .addOutputBus("1+", StatCollector.translateToLocal("vmd.ex.structure.output_bus"), 1)
            .toolTipFinisher();
        return tt;
    }

    @Override
    public void construct(ItemStack stackSize, boolean hintsOnly) {
        buildPiece("main", stackSize, hintsOnly, 1, 6, 0);
    }

    @Override
    public int survivalConstruct(ItemStack stackSize, int elementBudget, ISurvivalBuildEnvironment env) {
        if (mMachine) return -1;
        return survivalBuildPiece("main", stackSize, 1, 6, 0, elementBudget, env, false, true);
    }

    @Override
    public void checkMachine(IGregTechTileEntity aBaseMetaTileEntity, ItemStack aStack, List<StructureError> errors) {
        if (!checkPiece("main", 1, 6, 0, errors)) return;
        checkHatches(errors);
        if (getMaxEnergyHatchTier() < getMinTier()) {
            errors.add(StructureErrors.energyHatchTierTooLow(getMinTier()));
        }
    }

    /** checkHasAnyEnergy：普通仓与异构仓任一非空即通过，仅摆异构仓不被父类 checkHasEnergyHatch 误判。 */
    @Override
    protected void checkHatches(List<StructureError> errors) {
        checkHasAnyEnergy(errors);
        checkOneMaintenanceHatch(errors);
        checkHasOutputBus(errors);
    }

    /** 默认 drainEnergyInput 只抽普通仓，异构仓储能取不到；统一经 ExoticEnergyInputHelper 抽电。 */
    @Override
    public boolean drainEnergyInput(long aEU) {
        return ExoticEnergyInputHelper.drainEnergy(aEU, Iterables.concat(mEnergyHatches, mExoticEnergyHatches));
    }

    /** EX 产量倍率生效点：完工 handleOutputs 逐堆调到这里叠倍率；独立 vmtweak 路径同样生效。 */
    @Override
    public void addOutputPartial(ItemStack stack) {
        if (stack != null) applyOutputYield(stack, getTotalYieldFactor());
        super.addOutputPartial(stack);
    }

    /** 用 long 叠乘 GT 已计入档位和惰性气体的数量，并保留原有 int 上限。 */
    private static void applyOutputYield(ItemStack output, long yieldFactor) {
        output.stackSize = (int) Math.min((long) output.stackSize * yieldFactor, Integer.MAX_VALUE);
    }

    /** GT 只在 mOutputItems 非 null 时写标签且不清旧标签；EX 交付走 addOutputPartial，恒清空防旧档幽灵产物行。 */
    @Override
    public void loadNBTData(NBTTagCompound tag) {
        super.loadNBTData(tag);
        mOutputItems = GTValues.emptyItemStackArray;
    }

    /** 耗电按有效电压档收 1A（GT 标准电压 V，覆盖父类 VP=2A 口径）；max 兜底有效档不低于本机档。 */
    @Override
    protected void setElectricityStats() {
        super.setElectricityStats();
        final int effective = Math.max(getMaxEnergyHatchTier(), getMinTier());
        this.mEUt = -Math.toIntExact(GTValues.V[effective]);
    }

    /** 有效电压档：普通仓与异构仓统一折算，无有效仓 -1（GT 超频语义，见 {@link EnergyHatchTiers}）。 */
    private int getMaxEnergyHatchTier() {
        return EnergyHatchTiers.effectiveTier(mEnergyHatches, mExoticEnergyHatches);
    }

    /** 电压产量加成系数：EX III（IV 档机）每档 ×12，EX I/II 每档 ×8。 */
    private int getVoltageBoostPerTier() {
        return getMinTier() == VoltageIndex.IV ? 12 : 8;
    }

    /** 有效档每高一级产量乘 {@link #getVoltageBoostPerTier()}；无有效档不加成；diff ≤ 14，12^14 仍在 long 内，饱和防调参溢出。 */
    private long getVoltageYieldFactor() {
        final int diff = Math.max(0, getMaxEnergyHatchTier() - getMinTier());
        final int boost = getVoltageBoostPerTier();
        long factor = 1L;
        for (int i = 0; i < diff; i++) {
            if (factor > Long.MAX_VALUE / boost) return Long.MAX_VALUE;
            factor *= boost;
        }
        return factor;
    }

    /** 复刻 GT5u 5.09.51.x 的气体提示行构建（5.09.54.x 已移除该方法）。 */
    private String createGasString(EnumChatFormatting color, String gas, int boost) {
        return String.format(
            "%s%s%s : %s%dx%s",
            color,
            gas,
            EnumChatFormatting.GRAY,
            EnumChatFormatting.GOLD,
            boost,
            EnumChatFormatting.GRAY);
    }
}
