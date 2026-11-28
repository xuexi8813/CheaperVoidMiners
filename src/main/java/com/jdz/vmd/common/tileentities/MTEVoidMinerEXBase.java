package com.jdz.vmd.common.tileentities;

import static com.gtnewhorizon.structurelib.structure.StructureUtility.ofBlock;
import static com.gtnewhorizon.structurelib.structure.StructureUtility.transpose;
import static gregtech.api.enums.GTValues.VN;
import static gregtech.api.enums.HatchElement.*;
import static gregtech.api.util.GTStructureUtility.buildHatchAdder;
import static gregtech.api.util.GTStructureUtility.ofFrame;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.util.StatCollector;
import net.minecraftforge.common.util.Constants.NBT;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;

import com.google.common.collect.Iterables;
import com.gtnewhorizon.structurelib.structure.IStructureDefinition;
import com.gtnewhorizon.structurelib.structure.ISurvivalBuildEnvironment;
import com.gtnewhorizon.structurelib.structure.StructureDefinition;
import com.jdz.vmd.api.IVoidMinerOverride;

import bwcrossmod.galacticgreg.MTEVoidMinerBase;
import gregtech.api.enums.GTValues;
import gregtech.api.enums.ItemList;
import gregtech.api.enums.Materials;
import gregtech.api.enums.OrePrefixes;
import gregtech.api.enums.VoltageIndex;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.metatileentity.implementations.MTEHatch;
import gregtech.api.metatileentity.implementations.MTEHatchEnergy;
import gregtech.api.structure.error.StructureError;
import gregtech.api.structure.error.StructureErrors;
import gregtech.api.util.ExoticEnergyInputHelper;
import gregtech.api.util.GTOreDictUnificator;
import gregtech.api.util.GTUtility;
import gregtech.api.util.MultiblockTooltipBuilder;
import gregtech.api.util.shutdown.ShutDownReason;

/**
 * EX 虚空采矿机基类，定制结构与产量。GT 确认开工后封存已通过筛选并计入倍率的产出，
 * 供原生多方块终端显示，并在完工时按原顺序交付。
 */
public abstract class MTEVoidMinerEXBase<T extends MTEVoidMinerEXBase<T>> extends MTEVoidMinerBase<T> {

    /** 记录封存产出恢复等诊断信息，命名沿用本 mod 统一的 "CheaperVoidMiners" logger。 */
    private static final Logger LOG = LogManager.getLogger("CheaperVoidMiners");

    /** 惰性气体供给速率（L/s），复刻父类 MTEVoidMinerBase 的私有常量 NOBLE_GAS_CONSUMPTION_PER_TIER（不可直接访问）。 */
    private static final int NOBLE_GAS_SUPPLY_RATE_PER_SECOND = 2;

    /**
     * EX 固定产量倍率，乘在父类已计入档位和惰性气体加成的堆叠量上。
     */
    private static final int OUTPUT_ENHANCEMENT_FACTOR = 24;

    /** 本机完整产量倍率：EX 加强 ×24 × 机器升级项 × 电压项，超 long 时饱和，最终仍由 {@link #applyOutputYield} 按 int 上限截断。 */
    private long getTotalYieldFactor() {
        final long base = (long) OUTPUT_ENHANCEMENT_FACTOR * getMachineUpgradeFactor();
        final long voltage = getVoltageYieldFactor();
        if (base > Long.MAX_VALUE / voltage) return Long.MAX_VALUE;
        return base * voltage;
    }

    /**
     * 机器升级项：每升一档 EX 机器（EX I→II→III）产量 ×64。上游 TIER_MULTIPLIER 自带每档 ×2（4/8/16），
     * 此处乘 32^rung（2^5rung，rung = (档位 − LV)/2）抵消后，纯机器升级提升恰为每档 ×64。
     * rung 上界按 GT 最高档 15 计为 7，位移 ≤ 35，long 空间安全。
     */
    private long getMachineUpgradeFactor() {
        final int rung = (getMinTier() - 1) / 2;
        return 1L << (5 * rung);
    }

    /** 存档区分已封存的空计划与升级前尚未抽矿的在制批次。 */
    private static final String OUTPUT_PLAN_TAG = "vmd$exOutputPlanned";

    /** 仅标识计划是否封存；实际队列由 GT 的 mOutputItems 保存。 */
    private boolean outputPlanned;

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
                // Energy.or(ExoticEnergy)：GT 多能量形态机器（吸热冰箱、放热炉等）的统一写法，把多安/无线/激光隧道仓
                // 经 ExoticEnergyInputHelper 注册表一并收进 mExoticEnergyHatches；atLeast 是接受集合，不含数量下限。
                buildHatchAdder(clazz).atLeast(InputHatch, OutputBus, InputBus, Maintenance, Energy.or(ExoticEnergy))
                    .hint(1)
                    .casingIndex(getControllerTextureIndex())
                    .buildAndChain(
                        getItemList().getBlock(),
                        getItemList().get(0)
                            .getItemDamage()))
            .build();
    }

    /** 工具提示文案全部走 vmd.ex.* lang 键实现双语；动态数值（EU/t、气体速率、产出速度、电压档）由 translateToLocalFormatted 注入。 */
    @Override
    protected MultiblockTooltipBuilder createTooltip() {
        final MultiblockTooltipBuilder tt = new MultiblockTooltipBuilder();
        tt.addMachineType(StatCollector.translateToLocal("vmd.ex.machine_type"))
            .addInfo(
                StatCollector
                    .translateToLocalFormatted("vmd.ex.eu", numberFormat.format(GTValues.VP[this.getMinTier()])))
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

    /**
     * 父类 {@link MTEVoidMinerBase#checkHatches} 的能源仓存在性检查（checkHasEnergyHatch）只数普通能源仓，
     * 而多安/无线/激光隧道仓由 ExoticEnergy 元素收进 mExoticEnergyHatches，"仅摆异构仓"会被误判缺能源仓。
     * 改用 GT 自身支持异构能源仓的 checkHasAnyEnergy（两个列表任一非空即通过，同吸热冰箱的做法），
     * 其余检查保持与父类一致。
     */
    @Override
    protected void checkHatches(List<StructureError> errors) {
        checkHasAnyEnergy(errors);
        checkOneMaintenanceHatch(errors);
        checkHasOutputBus(errors);
    }

    /**
     * 对齐 GT 的 MTEExtendedPowerMultiBlockBase 供电路径：普通仓与异构仓统一经
     * {@link ExoticEnergyInputHelper#drainEnergy} 抽电。默认实现（MTEMultiBlockBase#drainEnergyInput）
     * 只抽普通仓，异构仓的储能永远抽不到、形同虚设。
     */
    @Override
    public boolean drainEnergyInput(long aEU) {
        return ExoticEnergyInputHelper.drainEnergy(aEU, Iterables.concat(mEnergyHatches, mExoticEnergyHatches));
    }

    /** 在 GT 成功结算输入后，用关窗前的输入封存产出，即使结果为空也不再抽矿。 */
    public final void sealOutputPlan(IVoidMinerOverride minerOverride, ArrayList<ItemStack> inputs) {
        if (outputPlanned) return;

        final ItemStack[] outputs = minerOverride.vmd$captureExOutputs(inputs);
        final long yieldFactor = getTotalYieldFactor();
        for (ItemStack output : outputs) applyOutputYield(output, yieldFactor);
        mOutputItems = outputs;
        outputPlanned = true;
    }

    /** 没有计划的旧在制批次及独立 vmtweak 路径仍在完工时放大产量。 */
    @Override
    public void addOutputPartial(ItemStack stack) {
        if (stack != null) applyOutputYield(stack, getTotalYieldFactor());
        super.addOutputPartial(stack);
    }

    /** 用 long 叠乘 GT 已计入档位和惰性气体的数量，并保留原有 int 上限。 */
    private static void applyOutputYield(ItemStack output, long yieldFactor) {
        output.stackSize = (int) Math.min((long) output.stackSize * yieldFactor, Integer.MAX_VALUE);
    }

    /** 按原抽矿顺序交给 GT 的逐堆尝试输出，不走合批输出，也不再次叠乘倍率。 */
    @Override
    public boolean addItemOutputs(@NotNull ItemStack[] outputs) {
        if (!outputPlanned) return super.addItemOutputs(outputs);

        boolean allEjected = true;
        for (ItemStack output : outputs) {
            if (output == null) continue;
            final ItemStack remaining = output.copy();
            super.addOutputPartial(remaining);
            allEjected &= remaining.stackSize == 0;
        }
        return allEjected;
    }

    @Override
    protected void outputAfterRecipe() {
        if (!outputPlanned) {
            super.outputAfterRecipe();
            return;
        }
        outputPlanned = false;
        updateSlots();
    }

    @Override
    public void stopMachine(@NotNull ShutDownReason reason) {
        super.stopMachine(reason);
        outputPlanned = false;
    }

    @Override
    public void saveNBTData(NBTTagCompound tag) {
        super.saveNBTData(tag);
        if (outputPlanned) {
            tag.setBoolean(OUTPUT_PLAN_TAG, true);
        } else {
            tag.removeTag(OUTPUT_PLAN_TAG);
        }
    }

    @Override
    public void loadNBTData(NBTTagCompound tag) {
        super.loadNBTData(tag);
        outputPlanned = mMaxProgresstime > 0 && tag.getBoolean(OUTPUT_PLAN_TAG);
        if (!outputPlanned) {
            // GT 只在 mOutputItems 非 null 时写 length 标签且不清旧标签，停机重载会恢复出上一批的幽灵数组；
            // EX 语义下未封存期间 mOutputItems 无意义，强制清空以保证终端“不产出就不显示”。
            mOutputItems = GTValues.emptyItemStackArray;
            return;
        }

        // GT 的 loadItem 会矿辞统一；从原有记录恢复准确的物品、损伤值和 NBT。
        final int count = tag.getInteger("mOutputItemsLength");
        if (count == 0) {
            mOutputItems = GTValues.emptyItemStackArray;
            return;
        }
        int restored = 0;
        for (int i = 0; i < count; i++) {
            final NBTTagCompound rawOutput = tag.getCompoundTag("mOutputItem" + i);
            final ItemStack output = ItemStack.loadItemStackFromNBT(rawOutput);
            if (output != null && rawOutput.hasKey("Count", NBT.TAG_INT)) {
                output.stackSize = rawOutput.getInteger("Count");
            }
            if (output != null) restored++;
            mOutputItems[i] = output;
        }
        LOG.debug("Restored {} of {} sealed EX output stacks on load", restored, count);
    }

    /**
     * 有效电压档：普通能源仓与异构能源仓（多安/无线/激光隧道仓）统一参与折算后的最高电压档
     * （GT 标准电压索引，LV..UHV 乃至更高）。动机：GT 超频公式为 floor(log4(功率))——把同电压档能源仓的
     * 工作安培（maxWorkingAmperesIn，普通仓 2A、多安/隧道仓为标称安培）求和，每 ×4 折算该组 +1 档、
     * 单档提升最多 +2 的既定语义；不同电压档的安培不合并，各组有效档 = 电压档 + 提升量，取各组最大值。
     * 无有效能源仓时返回失败档 -1（与流体钻机同语义，见 {@link #getVoltageYieldFactor} 的调用时机论证）。
     */
    private int getMaxEnergyHatchTier() {
        final Map<Long, Long> ampsByVoltage = new HashMap<>();
        for (MTEHatchEnergy hatch : GTUtility.validMTEList(mEnergyHatches)) {
            accumulateGroupAmps(ampsByVoltage, hatch);
        }
        for (MTEHatch hatch : GTUtility.validMTEList(mExoticEnergyHatches)) {
            accumulateGroupAmps(ampsByVoltage, hatch);
        }
        int maxTier = -1;
        for (Map.Entry<Long, Long> group : ampsByVoltage.entrySet()) {
            // 同档安培每 ×4 折 +1 档（floor(log4)），单档最多 +2；0..3 安培自然折为 0 档提升。
            long amps = group.getValue();
            int boost = 0;
            while ((amps >>= 2) > 0 && boost < 2) boost++;
            maxTier = Math.max(maxTier, GTUtility.getTier(group.getKey()) + boost);
        }
        return maxTier;
    }

    /** 把单个能源仓按输入电压归组并累加工作安培：同档求和，不同档互不影响。 */
    private static void accumulateGroupAmps(Map<Long, Long> ampsByVoltage, MTEHatch hatch) {
        final long voltage = hatch.getBaseMetaTileEntity()
            .getInputVoltage();
        ampsByVoltage.merge(voltage, hatch.maxWorkingAmperesIn(), Long::sum);
    }

    /** 电压产量加成系数：EX III（IV 档机）每档 ×24，EX I/II 每档 ×8。 */
    private int getVoltageBoostPerTier() {
        return getMinTier() == VoltageIndex.IV ? 24 : 8;
    }

    /**
     * 有效电压档（{@link #getMaxEnergyHatchTier()} 的分组折算口径）每高于本机一级，产量乘
     * {@link #getVoltageBoostPerTier()}（EX I/II ×8、EX III ×24）；无有效档时不加成。
     * GT 最高档为 15，本机最低为 LV（1），diff 上界为 14，此时 24^14 已超 long，保留饱和逻辑封顶。
     */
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

    /** 复刻 GT5u 5.09.51.x 的气体提示行构建（钉定版本 5.09.54.x（275）已改用 markdown 描述页，该方法不复存在）。 */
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
