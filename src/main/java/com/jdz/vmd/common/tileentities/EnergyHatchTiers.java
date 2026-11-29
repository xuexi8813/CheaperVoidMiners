package com.jdz.vmd.common.tileentities;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import gregtech.api.enums.VoltageIndex;
import gregtech.api.metatileentity.implementations.MTEHatch;
import gregtech.api.metatileentity.implementations.MTEHatchEnergy;
import gregtech.api.util.GTUtility;

/**
 * 普通仓与异构仓统一折算有效电压档：GT 超频语义 floor(log4(功率))——同档安培求和，每 ×4 折 +1 档、
 * 单档最多 +2，各档取最大；电压为 GT long 口径。返回值钳制于 {@link VoltageIndex#MAX}（MaxV），
 * 防私货超 MAX 电压仓落入 error tier 槽位或越界；-1 哨兵（无有效仓）不受影响。
 */
public final class EnergyHatchTiers {

    private EnergyHatchTiers() {}

    /** @return 有效电压档，超 {@link VoltageIndex#MAX} 钳制为 MAX；无有效能源仓时为 -1。 */
    public static int effectiveTier(List<MTEHatchEnergy> energyHatches, List<MTEHatch> exoticEnergyHatches) {
        final Map<Long, Long> ampsByVoltage = new HashMap<>();
        for (MTEHatchEnergy hatch : GTUtility.validMTEList(energyHatches)) {
            accumulate(ampsByVoltage, hatch);
        }
        for (MTEHatch hatch : GTUtility.validMTEList(exoticEnergyHatches)) {
            accumulate(ampsByVoltage, hatch);
        }
        int maxTier = -1;
        for (Map.Entry<Long, Long> group : ampsByVoltage.entrySet()) {
            long amps = group.getValue();
            int boost = 0;
            while ((amps >>= 2) > 0 && boost < 2) boost++;
            maxTier = Math.max(maxTier, GTUtility.getTier(group.getKey()) + boost);
        }
        return Math.min(maxTier, VoltageIndex.MAX);
    }

    /** 按输入电压归组累加工作安培。 */
    private static void accumulate(Map<Long, Long> ampsByVoltage, MTEHatch hatch) {
        final long voltage = hatch.getBaseMetaTileEntity()
            .getInputVoltage();
        ampsByVoltage.merge(voltage, hatch.maxWorkingAmperesIn(), Long::sum);
    }
}
