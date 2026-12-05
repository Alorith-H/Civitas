package com.civitas.data;

import com.civitas.Civitas;
import net.minecraft.resources.ResourceLocation;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** Server-side, data-pack backed content registries. */
public final class CivitasData {
    private static Map<ResourceLocation, BuildingType> buildings = Map.of();
    private static Map<ResourceLocation, JobType> jobs = Map.of();
    private static PlanningRules rules = PlanningRules.defaults();

    private CivitasData() {
    }

    public static void setBuildings(Map<ResourceLocation, BuildingType> loaded) {
        buildings = Map.copyOf(loaded);
        Civitas.LOGGER.info("Civitas loaded {} building types from data packs", buildings.size());
    }

    public static void setJobs(Map<ResourceLocation, JobType> loaded) {
        jobs = Map.copyOf(loaded);
        Civitas.LOGGER.info("Civitas loaded {} job types from data packs", jobs.size());
    }

    public static void setRules(PlanningRules loaded) {
        rules = loaded;
        Civitas.LOGGER.info("Civitas loaded planning rules (radius={}, planInterval={})",
                rules.territoryRadius(), rules.planIntervalTicks());
    }

    public static Collection<BuildingType> allBuildings() {
        return buildings.values();
    }

    public static Collection<JobType> allJobs() {
        return jobs.values();
    }

    public static Optional<BuildingType> building(ResourceLocation id) {
        return Optional.ofNullable(buildings.get(id));
    }

    public static BuildingType buildingOrNull(ResourceLocation id) {
        return buildings.get(id);
    }

    public static Optional<JobType> job(ResourceLocation id) {
        return Optional.ofNullable(jobs.get(id));
    }

    public static JobType jobOrNull(ResourceLocation id) {
        return jobs.get(id);
    }

    public static JobType jobOrNull(String id) {
        ResourceLocation rl = ResourceLocation.tryParse(id);
        return rl == null ? null : jobs.get(rl);
    }

    public static PlanningRules rules() {
        return rules;
    }

    public static Map<ResourceLocation, BuildingType> buildingMap() {
        return new LinkedHashMap<>(buildings);
    }

    public static Map<ResourceLocation, JobType> jobMap() {
        return new LinkedHashMap<>(jobs);
    }
}
