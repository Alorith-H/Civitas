package com.civitas.town;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.Level;

import java.util.UUID;

/**
 * Offline R107 role resolution, permission matrix, appointment and persist checks.
 */
public final class TownRolesRegression {
    private static final UUID MAYOR = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID OFFICER = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID CITIZEN = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final UUID VISITOR = UUID.fromString("00000000-0000-4000-8000-000000000004");

    private TownRolesRegression() {
    }

    public static void run() {
        Town town = newTown();
        town.members.put(MAYOR, new Member(MAYOR, "镇长甲", Member.Role.FOUNDER));
        town.members.put(OFFICER, new Member(OFFICER, "官员乙", Member.Role.CITIZEN));
        town.members.put(CITIZEN, new Member(CITIZEN, "市民丙", Member.Role.CITIZEN));

        assert TownRoles.of(town, MAYOR) == TownRoles.Kind.MAYOR;
        assert TownRoles.of(town, OFFICER) == TownRoles.Kind.MEMBER;
        assert TownRoles.of(town, CITIZEN) == TownRoles.Kind.MEMBER;
        assert TownRoles.of(town, VISITOR) == TownRoles.Kind.VISITOR;
        assert TownRoles.isMayor(town, MAYOR);
        assert !TownRoles.isMayor(town, OFFICER);
        assert TownRoles.isManager(town, MAYOR);
        assert !TownRoles.isManager(town, CITIZEN);
        assert TownRoles.canView(town, CITIZEN);
        assert !TownRoles.canView(town, VISITOR);
        assert town.isManager(MAYOR) && town.isMember(CITIZEN) && !town.isMember(VISITOR);

        TownRoles.Outcome denied = TownRoles.appointOfficer(town, CITIZEN, "官员乙", 10L);
        assert !denied.ok && town.members.get(OFFICER).role == Member.Role.CITIZEN;
        TownRoles.Outcome unknown = TownRoles.appointOfficer(town, MAYOR, "路人", 11L);
        assert !unknown.ok;
        TownRoles.Outcome mayorTarget = TownRoles.appointOfficer(town, MAYOR, "镇长甲", 12L);
        assert !mayorTarget.ok && town.members.get(MAYOR).role == Member.Role.FOUNDER;

        TownRoles.Outcome appointed = TownRoles.appointOfficer(town, MAYOR, "官员乙", 13L);
        assert appointed.ok && appointed.changed;
        assert town.members.get(OFFICER).role == Member.Role.OFFICIAL;
        assert TownRoles.of(town, OFFICER) == TownRoles.Kind.OFFICER;
        assert TownRoles.isManager(town, OFFICER);
        assert !TownRoles.isMayor(town, OFFICER);
        assert "任命官员 官员乙".equals(appointed.chronicleText);
        assert TownChronicle.record(town, 1L, 13L, "role", appointed.chronicleKey, appointed.chronicleText);
        assert !TownChronicle.record(town, 1L, 13L, "role", appointed.chronicleKey, appointed.chronicleText);

        TownRoles.Outcome duplicate = TownRoles.appointOfficer(town, MAYOR, "官员乙", 14L);
        assert !duplicate.ok && town.members.get(OFFICER).role == Member.Role.OFFICIAL;
        assert town.chronicle.size() == 1;

        assert TownDecrees.apply(town, OFFICER, "gathering", "off", 15L).ok == false;
        assert town.gatheringEnabled;
        assert TownDecrees.apply(town, MAYOR, "tax", "8", 16L).ok;
        assert town.marketTaxPercent == 8;
        town.immigrationEnabled = true;
        assert TownRoles.isManager(town, OFFICER);

        CompoundTag saved = town.save();
        Town restored = Town.load(saved);
        assert restored.members.get(OFFICER).role == Member.Role.OFFICIAL;
        assert TownRoles.of(restored, OFFICER) == TownRoles.Kind.OFFICER;
        assert TownRoles.of(restored, MAYOR) == TownRoles.Kind.MAYOR;
        assert restored.chronicle.size() == town.chronicle.size();

        TownRoles.Outcome removed = TownRoles.removeOfficer(town, MAYOR, OFFICER.toString(), 17L);
        assert removed.ok && town.members.get(OFFICER).role == Member.Role.CITIZEN;
        assert TownRoles.of(town, OFFICER) == TownRoles.Kind.MEMBER;
        assert !TownRoles.isManager(town, OFFICER);
        TownRoles.Outcome removeAgain = TownRoles.removeOfficer(town, MAYOR, "官员乙", 18L);
        assert !removeAgain.ok && town.members.get(OFFICER).role == Member.Role.CITIZEN;
        TownRoles.Outcome visitorAppoint = TownRoles.appointOfficer(town, VISITOR, "市民丙", 19L);
        assert !visitorAppoint.ok && town.members.get(CITIZEN).role == Member.Role.CITIZEN;
    }

    private static Town newTown() {
        return new Town(UUID.fromString("00000000-0000-4000-8000-000000000107"),
                "RoleTown", MAYOR, Level.OVERWORLD, BlockPos.ZERO);
    }
}
