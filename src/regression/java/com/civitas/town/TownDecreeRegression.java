package com.civitas.town;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.Level;

import java.util.UUID;

/**
 * Offline R105 decree defaults, validation, permission and persist checks.
 */
public final class TownDecreeRegression {
    private static final UUID MAYOR = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID MEMBER = UUID.fromString("00000000-0000-4000-8000-000000000002");

    private TownDecreeRegression() {
    }

    public static void run() {
        Town town = newTown();
        town.members.put(MAYOR, new Member(MAYOR, "镇长", Member.Role.FOUNDER));
        assert town.gatheringEnabled == TownDecrees.DEFAULT_GATHERING;
        assert !town.curfewEnabled && TownDecrees.DEFAULT_CURFEW == false;
        assert town.reliefEnabled == TownDecrees.DEFAULT_RELIEF;
        assert town.marketTaxPercent == 5;
        assert town.immigrationEnabled;
        assert !town.autoApprove;
        assert TownDecrees.gatheringAllowed(town, 1000L);
        assert TownDecrees.gatheringAllowed(town, 14000L);
        assert TownDecrees.reliefEnabled(town);
        assert TownDecrees.listLines(town).size() == 8;
        assert TownDecrees.listLines(town).get(0).contains("税率 5");
        assert TownDecrees.listLines(town).get(3).contains("聚集 开");
        assert TownDecrees.listLines(town).get(4).contains("宵禁 关");
        assert TownDecrees.listLines(town).get(5).contains("救济 开");
        assert TownDecrees.listLines(town).get(6).contains("采购预算 不限");
        assert TownDecrees.listLines(town).get(7).contains("救济预算 不限");
        assert town.procurementBudget == -1 && town.reliefBudget == -1;
        assert TownDecrees.canView(town, MAYOR);
        assert !TownDecrees.canView(town, MEMBER);
        town.members.put(MEMBER, new Member(MEMBER, "成员", Member.Role.CITIZEN));
        assert TownDecrees.canView(town, MEMBER);
        assert !TownDecrees.isMayor(town, MEMBER);

        TownDecrees.Outcome denied = TownDecrees.apply(town, MEMBER, "gathering", "off", 10L);
        assert !denied.ok && !denied.changed;
        assert town.gatheringEnabled;
        TownDecrees.Outcome deniedBudget = TownDecrees.apply(town, MEMBER, "procurement_budget", "40", 10L);
        assert !deniedBudget.ok && town.procurementBudget == -1;
        TownDecrees.Outcome unknown = TownDecrees.apply(town, MAYOR, "hours", "off", 11L);
        assert !unknown.ok && town.gatheringEnabled;
        TownDecrees.Outcome badToggle = TownDecrees.apply(town, MAYOR, "gathering", "maybe", 12L);
        assert !badToggle.ok && town.gatheringEnabled;
        TownDecrees.Outcome badTax = TownDecrees.apply(town, MAYOR, "tax", "99", 13L);
        assert !badTax.ok && town.marketTaxPercent == 5;
        TownDecrees.Outcome badTaxWord = TownDecrees.apply(town, MAYOR, "tax", "high", 14L);
        assert !badTaxWord.ok && town.marketTaxPercent == 5;

        TownDecrees.Outcome gathering = TownDecrees.apply(town, MAYOR, "gathering", "off", 20L);
        assert gathering.ok && gathering.changed;
        assert !town.gatheringEnabled;
        assert "法令 聚集 关闭".equals(gathering.chronicleText);
        assert TownChronicle.record(town, 1L, 20L, "decree", gathering.chronicleKey, gathering.chronicleText);
        assert !TownChronicle.record(town, 1L, 20L, "decree", gathering.chronicleKey, gathering.chronicleText);
        assert town.chronicle.size() == 1;
        assert !TownDecrees.gatheringAllowed(town, 1000L);

        TownDecrees.Outcome same = TownDecrees.apply(town, MAYOR, "gathering", "off", 21L);
        assert same.ok && !same.changed;
        assert town.chronicle.size() == 1;

        TownDecrees.Outcome relief = TownDecrees.apply(town, MAYOR, "救济", "关", 22L);
        assert relief.ok && relief.changed && !town.reliefEnabled;
        assert "法令 救济 关闭".equals(relief.chronicleText);
        TownChronicle.record(town, 1L, 22L, "decree", relief.chronicleKey, relief.chronicleText);

        TownDecrees.Outcome tax = TownDecrees.apply(town, MAYOR, "tax", "10", 23L);
        assert tax.ok && town.marketTaxPercent == 10;
        TownDecrees.Outcome immigration = TownDecrees.apply(town, MAYOR, "immigration", "off", 24L);
        assert immigration.ok && !town.immigrationEnabled;
        TownDecrees.Outcome auto = TownDecrees.apply(town, MAYOR, "auto", "on", 25L);
        assert auto.ok && town.autoApprove;

        town.gatheringEnabled = true;
        TownDecrees.Outcome curfew = TownDecrees.apply(town, MAYOR, "curfew", "on", 26L);
        assert curfew.ok && town.curfewEnabled;
        assert TownDecrees.gatheringAllowed(town, 1000L);
        assert !TownDecrees.gatheringAllowed(town, 14000L);
        assert !TownDecrees.night(1000L);
        assert TownDecrees.night(14000L);
        assert TownDecrees.night(23000L);
        assert !TownDecrees.night(23001L);

        TownDecrees.Outcome procurement = TownDecrees.apply(town, MAYOR, "procurement_budget", "40", 27L);
        assert procurement.ok && town.procurementBudget == 40;
        assert "法令 采购预算 40".equals(procurement.chronicleText);
        TownDecrees.Outcome reliefBudget = TownDecrees.apply(town, MAYOR, "relief_budget", "25", 28L);
        assert reliefBudget.ok && town.reliefBudget == 25;
        TownDecrees.Outcome badBudget = TownDecrees.apply(town, MAYOR, "procurement_budget", "-1", 29L);
        assert !badBudget.ok && town.procurementBudget == 40;
        TownDecrees.Outcome clearBudget = TownDecrees.apply(town, MAYOR, "procurement_budget", "off", 30L);
        assert clearBudget.ok && town.procurementBudget == -1;
        assert "法令 采购预算 不限".equals(clearBudget.chronicleText);
        town.procurementBudget = 40;

        CompoundTag saved = town.save();
        Town restored = Town.load(saved);
        assert restored.gatheringEnabled == town.gatheringEnabled;
        assert restored.curfewEnabled == town.curfewEnabled;
        assert restored.reliefEnabled == town.reliefEnabled;
        assert restored.marketTaxPercent == 10;
        assert !restored.immigrationEnabled;
        assert restored.autoApprove;
        assert restored.procurementBudget == 40;
        assert restored.reliefBudget == 25;
        assert restored.chronicle.size() == town.chronicle.size();

        CompoundTag missing = town.save();
        missing.remove("gatheringEnabled");
        missing.remove("curfewEnabled");
        missing.remove("reliefEnabled");
        Town defaults = Town.load(missing);
        assert defaults.gatheringEnabled;
        assert !defaults.curfewEnabled;
        assert defaults.reliefEnabled;
        assert TownDecrees.gatheringAllowed(defaults, 14000L);
        assert TownDecrees.reliefEnabled(defaults);
    }

    private static Town newTown() {
        return new Town(UUID.fromString("00000000-0000-4000-8000-000000000105"),
                "DecreeTown", MAYOR, Level.OVERWORLD, BlockPos.ZERO);
    }
}
