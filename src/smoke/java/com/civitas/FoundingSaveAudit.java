package com.civitas;

import com.civitas.town.BuildingStatus;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;

/** Read the closed charter save after the integrated server exits, without launching a world. */
public final class FoundingSaveAudit {
    private FoundingSaveAudit() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("expected charter UUID and minimum steps");
        String world = UUID.fromString(args[0]).toString();
        int minimum = Integer.parseInt(args[1]);
        var lines = Files.readAllLines(Path.of("founding-" + world + ".txt"));
        if (lines.size() != 2) throw new AssertionError("invalid founding receipt length");
        String[] ids = lines.getFirst().split(" ");
        if (ids.length != 5 || minimum <= 0 || minimum < Integer.parseInt(lines.getLast()) || minimum > 1153)
            throw new AssertionError("invalid founding receipt");
        var path = Path.of("saves", "SurvivalLoop-" + world, "data", "civitas_towns.dat");
        var root = NbtIo.readCompressed(path, NbtAccounter.create(64L << 20));
        var towns = root.getCompound("data").getList("towns", Tag.TAG_COMPOUND);
        if (towns.size() != 1) throw new AssertionError("unexpected town count " + towns.size());
        CompoundTag town = towns.getCompound(0);
        var halls = town.getList("buildings", Tag.TAG_COMPOUND);
        if (!town.getUUID("id").toString().equals(ids[0])
                || !town.contains("auto", Tag.TAG_BYTE) || town.getBoolean("auto") || halls.size() != 1)
            throw new AssertionError("wrong founding town or building count");
        var hall = halls.getCompound(0);
        int placed = hall.getInt("placed");
        if (!hall.getUUID("id").toString().equals(ids[1]) || !"civitas:town_hall".equals(hall.getString("type"))
                || hall.getInt("blueprintVersion") != 27
                || hall.getInt("level") != 1 || hall.getInt("total") != 1153 || placed < minimum || placed > 1153)
            throw new AssertionError("wrong or rolled-back hall " + placed + " expected at least " + minimum);
        var crew = town.getList("citizens", Tag.TAG_COMPOUND);
        long wages = town.getLong("wageExpense");
        int treasury = town.getInt("treasuryYuan"), grant = town.getInt("foundingGrant");
        String balance = "steps=" + placed + " residents=" + crew.size() + " treasury=" + treasury
                + " wages=" + wages + " grant=" + grant;
        if (crew.size() != 3) throw new AssertionError("crew changed before save " + balance);
        var original = new HashMap<UUID, Integer>();
        for (int i = 2; i < ids.length; i++) {
            String[] entry = ids[i].split("=");
            if (entry.length != 2 || original.put(UUID.fromString(entry[0]), Integer.parseInt(entry[1])) != null)
                throw new AssertionError("invalid founding crew");
        }
        long credited = 0;
        for (int i = 0; i < crew.size(); i++) {
            var member = crew.getCompound(i);
            Integer before = original.remove(member.getUUID("entity"));
            int savings = member.getInt("savings");
            if (before == null || before <= 0 || savings < before || !member.getBoolean("alive")
                    || !member.getBoolean("openingGranted"))
                throw new AssertionError("founding crew or savings changed " + balance);
            credited += savings - before;
        }
        long completions = hall.getList("history", Tag.TAG_COMPOUND).stream()
                .filter(t -> "completed".equals(((CompoundTag) t).getString("event"))).count();
        var status = BuildingStatus.valueOf(hall.getString("status"));
        boolean complete = status.operational();
        if (complete != (placed == 1153) || !complete && !status.underWorks())
            throw new AssertionError("unexpected hall state " + status + " " + balance);
        if (!town.contains("treasuryYuan", Tag.TAG_INT) || !town.contains("wageExpense", Tag.TAG_LONG)
                || !town.contains("foundingGrant", Tag.TAG_INT) || treasury < 0 || credited != wages
                || grant != (complete ? 500_000 : -1) || treasury + wages != Math.max(0, grant)
                || completions != (complete ? 1 : 0) || !complete && (!hall.getBoolean("hasSiteChest")
                || !town.getList("proposals", Tag.TAG_COMPOUND).isEmpty()))
            throw new AssertionError("founding ledger or completion changed " + balance);
        System.out.println("CHARTER SAVED " + world + " " + balance);
    }
}
