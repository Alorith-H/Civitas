package com.civitas.data;

import com.civitas.Civitas;
import com.civitas.town.Town;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

/** Server-side, data-pack backed content registries. */
public final class CivitasData {
    private static Map<ResourceLocation, BuildingType> buildings = Map.of();
    private static Map<ResourceLocation, JobType> jobs = Map.of();
    private static Map<String, ColonyStylePack> stylePacks = Map.of();
    private static PlanningRules rules = PlanningRules.defaults();

    private CivitasData() {
    }

    public static void setBuildings(Map<ResourceLocation, BuildingType> loaded) {
        buildings = Map.copyOf(loaded);
        Civitas.LOGGER.info("Civitas loaded {} building types from data packs", buildings.size());
    }

    public static void setStylePacks(Map<String, ColonyStylePack> loaded) {
        stylePacks = Map.copyOf(loaded);
        Civitas.LOGGER.info("Civitas loaded {} colony style packs", stylePacks.size());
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

    /** Base + style variants that are not pack metadata. Prefer {@link #resolveBuilding} for towns. */
    public static Collection<BuildingType> canonicalBuildings() {
        List<BuildingType> result = new ArrayList<>();
        for (BuildingType type : buildings.values()) {
            String path = type.id().getPath();
            // Style packs and era variants are selected by resolveBuilding, not listed twice.
            if (!path.startsWith("styles/") && !path.startsWith("eras/")) {
                result.add(type);
            }
        }
        return result;
    }

    public static Collection<JobType> allJobs() {
        return jobs.values();
    }

    public static Collection<ColonyStylePack> allStyles() {
        return stylePacks.values();
    }

    public static ColonyStylePack styleOrNull(String id) {
        return id == null ? null : stylePacks.get(id);
    }

    public static String defaultStyleId() {
        if (stylePacks.containsKey("medieval_oak")) {
            return "medieval_oak";
        }
        return stylePacks.isEmpty() ? "" : stylePacks.keySet().iterator().next();
    }

    public static String pickStyleId() {
        if (stylePacks.isEmpty()) {
            return "";
        }
        int total = 0;
        for (ColonyStylePack pack : stylePacks.values()) {
            total += pack.weight();
        }
        int roll = ThreadLocalRandom.current().nextInt(Math.max(1, total));
        int cursor = 0;
        for (ColonyStylePack pack : stylePacks.values()) {
            cursor += pack.weight();
            if (roll < cursor) {
                return pack.id();
            }
        }
        return defaultStyleId();
    }

    public static ResourceLocation styleBuildingId(String styleId, String kind) {
        return ResourceLocation.fromNamespaceAndPath("civitas", "styles/" + styleId + "/" + kind);
    }

    public static ResourceLocation eraBuildingId(String eraId, String kind) {
        return ResourceLocation.fromNamespaceAndPath("civitas", "eras/" + eraId + "/" + kind);
    }

    public static ResourceLocation styleEraBuildingId(String styleId, String eraId, String kind) {
        return ResourceLocation.fromNamespaceAndPath("civitas",
                "styles/" + styleId + "/eras/" + eraId + "/" + kind);
    }

    /**
     * Style pack first, then the unstyled building. From the traditional era up,
     * an era-specific blueprint wins when one is loaded. Missing later eras
     * fall back to the building's native look.
     */
    public static BuildingType resolveBuilding(Town town, String kind) {
        if (kind == null || kind.isBlank()) {
            return null;
        }
        String style = town != null && town.colonyStyle != null && !town.colonyStyle.isBlank()
                ? town.colonyStyle : defaultStyleId();
        com.civitas.city.Era era = com.civitas.city.EraManager.getEra(town);
        return resolveForEra(style, kind, era);
    }

    public static BuildingType resolveBuilding(String styleId, String kind) {
        return resolveForEra(styleId, kind, com.civitas.city.Era.PRIMITIVE);
    }

    private static BuildingType resolveForEra(String style, String kind, com.civitas.city.Era era) {
        if (kind == null || kind.isBlank()) {
            return null;
        }
        if (era != null && era.rank() >= com.civitas.city.Era.TRADITIONAL.rank()) {
            if (style != null && !style.isBlank()) {
                BuildingType styledEra = buildings.get(styleEraBuildingId(style, era.saveId(), kind));
                if (styledEra != null) {
                    return styledEra;
                }
            }
            BuildingType eraBuilding = buildings.get(eraBuildingId(era.saveId(), kind));
            if (eraBuilding != null) {
                return eraBuilding;
            }
        }
        if (style != null && !style.isBlank()) {
            BuildingType styled = buildings.get(styleBuildingId(style, kind));
            if (styled != null) {
                return styled;
            }
        }
        return buildings.get(ResourceLocation.fromNamespaceAndPath("civitas", kind));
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

    public static Map<String, ColonyStylePack> styleMap() {
        return new LinkedHashMap<>(stylePacks);
    }
}
