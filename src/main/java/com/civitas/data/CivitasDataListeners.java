package com.civitas.data;

import com.civitas.Civitas;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;

import java.util.LinkedHashMap;
import java.util.Map;

/** Three small listeners keep the data-pack folders independent and reloadable. */
public final class CivitasDataListeners {
    private CivitasDataListeners() {
    }

    public abstract static class BaseListener extends SimpleJsonResourceReloadListener {
        protected BaseListener(String directory) {
            super(new Gson(), directory);
        }

        @Override
        protected final void apply(Map<ResourceLocation, JsonElement> objects, ResourceManager manager,
                                   ProfilerFiller profiler) {
            load(objects);
        }

        protected abstract void load(Map<ResourceLocation, JsonElement> objects);
    }

    public static final class Buildings extends BaseListener {
        public Buildings() {
            super("buildings");
        }

        @Override
        protected void load(Map<ResourceLocation, JsonElement> objects) {
            Map<ResourceLocation, BuildingType> loaded = new LinkedHashMap<>();
            int failed = 0;
            for (Map.Entry<ResourceLocation, JsonElement> entry : objects.entrySet()) {
                ResourceLocation id = ResourceLocation.fromNamespaceAndPath("civitas", entry.getKey().getPath());
                try {
                    if (!entry.getValue().isJsonObject()) {
                        Civitas.LOGGER.error("Skipping building {}: root is not a JSON object", id);
                        failed++;
                        continue;
                    }
                    JsonObject json = entry.getValue().getAsJsonObject();
                    // BuildingType.parse runs BlueprintValidator (hard fail + soft warnings).
                    loaded.put(id, BuildingType.parse(id, json));
                } catch (Exception ex) {
                    failed++;
                    Civitas.LOGGER.error("Failed to load building {}: {}", id, ex.toString());
                }
            }
            CivitasData.setBuildings(loaded);
            Civitas.LOGGER.info(
                    "Civitas blueprints: {} loaded, {} rejected by BlueprintValidator. "
                            + "Auto-checks: size/rows/width, palette, doors, windows, lighting, "
                            + "interior path, stairs, roof, entrance blockage, era materials, upgrade plot.",
                    loaded.size(), failed);
        }
    }

    public static final class Jobs extends BaseListener {
        public Jobs() {
            super("jobs");
        }

        @Override
        protected void load(Map<ResourceLocation, JsonElement> objects) {
            Map<ResourceLocation, JobType> loaded = new LinkedHashMap<>();
            for (Map.Entry<ResourceLocation, JsonElement> entry : objects.entrySet()) {
                ResourceLocation id = ResourceLocation.fromNamespaceAndPath("civitas", entry.getKey().getPath());
                try {
                    if (!entry.getValue().isJsonObject()) {
                        continue;
                    }
                    loaded.put(id, JobType.parse(id, entry.getValue().getAsJsonObject()));
                } catch (Exception ex) {
                    Civitas.LOGGER.error("Failed to load job {}: {}", id, ex.toString());
                }
            }
            CivitasData.setJobs(loaded);
        }
    }

    public static final class Rules extends BaseListener {
        public Rules() {
            super("planning");
        }

        @Override
        protected void load(Map<ResourceLocation, JsonElement> objects) {
            JsonElement element = objects.get(ResourceLocation.fromNamespaceAndPath("civitas", "rules"));
            if (element == null || !element.isJsonObject()) {
                Civitas.LOGGER.warn("No civitas:rules planning JSON found, using defaults");
                CivitasData.setRules(PlanningRules.defaults());
                return;
            }
            try {
                CivitasData.setRules(PlanningRules.parse(element.getAsJsonObject()));
            } catch (Exception ex) {
                Civitas.LOGGER.error("Failed to load planning rules: {}", ex.toString());
                CivitasData.setRules(PlanningRules.defaults());
            }
        }
    }
}
