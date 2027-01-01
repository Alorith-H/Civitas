package com.civitas;

import com.civitas.town.BuildingInstance;
import com.civitas.town.CitizenMigration;
import com.civitas.town.FoundingRations;
import com.civitas.town.Town;
import com.civitas.town.TownStorage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;

/** Hand over requested food once, then reopen past the original emigration deadline. */
final class FoundingRationSmoke {
    private final String world, delivery;
    private final boolean reload;
    private final boolean meals = Boolean.getBoolean("civitas.checkHallMeals");
    private final Path receipt;
    private int loaves;
    private long deadline;

    static FoundingRationSmoke create(String run, String resume, boolean charter) {
        var id = System.getProperty("civitas.rationDelivery");
        if (id == null) return null;
        if (!charter || resume == null || resume.equals(id)) throw new AssertionError("charter copy required");
        return new FoundingRationSmoke(resume, UUID.fromString(id).toString(), !run.equals(id));
    }

    private FoundingRationSmoke(String world, String delivery, boolean reload) {
        this.world = world;
        this.delivery = delivery;
        this.reload = reload;
        receipt = Path.of("ration-delivery-" + delivery + ".txt");
    }

    String tick(ServerLevel level, ServerPlayer player, Town town, BuildingInstance hall, int ticks, int duration,
                int minimum) throws IOException {
        if (minimum <= 0 || hall.placedSteps < minimum || !town.founder.equals(player.getUUID())
                || FoundingRations.site(town) != hall || !TownStorage.foundationDepot(level, hall)
                || town.citizenCount() != 3 || town.treasuryYuan != 0 || town.wageExpense != 0)
            throw new AssertionError("wrong ration site, crew or finances");
        var chest = TownStorage.siteContainer(level, hall);
        int stock = TownStorage.count(List.of(chest), "minecraft:bread");
        String identity = String.join(" ", world, town.id.toString(), hall.id.toString(), delivery);
        long now = level.getDayTime();
        if (reload) {
            if (loaves == 0) {
                String line = Files.readString(receipt).strip();
                String[] parts = line.split(" ");
                if (parts.length != 6 || !line.startsWith(identity + " ")) throw new AssertionError("foreign ration receipt");
                loaves = Integer.parseInt(parts[4]);
                deadline = Long.parseLong(parts[5]);
                if (loaves < 1 || loaves > 6 || deadline <= now) throw new AssertionError("expected pre-departure copy");
            }
            if (stock != 0) throw new AssertionError("bread reappeared");
            if (ticks < duration) return null;
            if (!meals && (now <= deadline || town.aliveCitizens().stream().anyMatch(r ->
                    r.lowSatisfactionSince >= 0 && r.lowSatisfactionSince <= deadline - CitizenMigration.graceTicks())))
                throw new AssertionError("did not cross original deadline with recovered crew");
        } else {
            if (ticks > duration) throw new AssertionError("no request or incomplete meals, stock=" + stock);
            if (loaves == 0) {
                if (stock != 0 || Files.exists(receipt)) throw new AssertionError("not a fresh ration delivery");
                var box = new BlockPos(hall.siteChestX, hall.siteChestY, hall.siteChestZ);
                int count = FoundingRations.missing(level, town);
                if (count <= 0 || count > 6 || !SurvivalStartSmoke.requestedBread(hall, box, count)) return null;
                deadline = town.aliveCitizens().stream().mapToLong(r -> r.lowSatisfactionSince)
                        .filter(t -> t >= 0).min().orElseThrow() + CitizenMigration.graceTicks();
                if (now >= deadline) throw new AssertionError("too late to test prevention");
                FoundingSupplySmoke.deliver(level, player, box, Items.BREAD, count);
                if (TownStorage.count(List.of(chest), "minecraft:bread") != count) throw new AssertionError("wrong deposit");
                loaves = count;
                Files.writeString(receipt, identity + " " + loaves + " " + deadline, StandardOpenOption.CREATE_NEW);
                Civitas.LOGGER.info("RATIONS offered bread={} deadline={} day={} box={}", count, deadline, now, box);
                return null;
            }
            if (stock > 0 || town.aliveCitizens().stream().anyMatch(r -> r.lowSatisfactionSince >= 0)) return null;
            if (now >= deadline) throw new AssertionError("late recovery");
            if (meals && ticks < duration) return null;
        }
        if (meals) {
            if (now >= deadline || hall.placedSteps != minimum || town.aliveCitizens().stream().anyMatch(r ->
                    r.lowSatisfactionSince >= 0 || r.wageArrears <= 0 || r.hunger < 70))
                throw new AssertionError("expected fed original crew, still unpaid, before the migration deadline");
            Civitas.LOGGER.info("MEALS verified day={} steps={} remaining={} hunger={}", now, minimum, stock,
                    town.aliveCitizens().stream().map(r -> r.hunger).toList());
        }
        SurvivalStartSmoke.observe(level, town, hall);
        return (meals ? "PASS MEALS " : "PASS RATIONS ") + (reload ? "RESTART " : "DELIVERY ") + world + " " + delivery
                + " bread=" + loaves + " stored=0 deadline=" + deadline + " day=" + now + " " + hall.placedSteps + "/1153";
    }
}
