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
            // Preserve styled variants if Styles already applied (reload order-safe).
            Map<ResourceLocation, BuildingType> merged = new LinkedHashMap<>();
            for (Map.Entry<ResourceLocation, BuildingType> existing : CivitasData.buildingMap().entrySet()) {
                if (existing.getKey().getPath().startsWith("styles/")) {
                    merged.put(existing.getKey(), existing.getValue());
                }
            }
            merged.putAll(loaded);
            CivitasData.setBuildings(merged);
            Civitas.LOGGER.info(
                    "Civitas blueprints: {} base loaded, {} rejected by BlueprintValidator. "
                            + "Auto-checks: size/rows/width, palette, doors, windows, lighting, "
                            + "interior path, stairs, roof, entrance blockage, era materials, upgrade plot.",
                    loaded.size(), failed);
        }
    }

    /**
     * Loads MineColonies-inspired style packs from {@code data/civitas/styles/...}.
     * {@code pack.json} → metadata; other JSON → styled building blueprints.
     */
    public static final class Styles extends BaseListener {
        public Styles() {
            super("styles");
        }

        @Override
        protected void load(Map<ResourceLocation, JsonElement> objects) {
            Map<String, ColonyStylePack> packs = new LinkedHashMap<>();
            Map<ResourceLocation, BuildingType> styled = new LinkedHashMap<>();
            int failed = 0;
            for (Map.Entry<ResourceLocation, JsonElement> entry : objects.entrySet()) {
                String path = entry.getKey().getPath();
                if (!entry.getValue().isJsonObject()) {
                    continue;
                }
                JsonObject json = entry.getValue().getAsJsonObject();
                int slash = path.indexOf('/');
                if (slash <= 0) {
                    continue;
                }
                String styleId = path.substring(0, slash);
                String file = path.substring(slash + 1);
                if ("pack".equals(file)) {
                    packs.put(styleId, ColonyStylePack.parse(styleId, json));
                    continue;
                }
                ResourceLocation id = ResourceLocation.fromNamespaceAndPath("civitas",
                        "styles/" + styleId + "/" + file);
                try {
                    if (!json.has("layers")) {
                        continue;
                    }
                    if (!json.has("kind")) {
                        json.addProperty("kind", file);
                    }
                    styled.put(id, BuildingType.parse(id, json));
                } catch (Exception ex) {
                    failed++;
                    Civitas.LOGGER.error("Failed to load style blueprint {}: {}", id, ex.toString());
                }
            }
            Map<ResourceLocation, BuildingType> merged = new LinkedHashMap<>();
            for (Map.Entry<ResourceLocation, BuildingType> existing : CivitasData.buildingMap().entrySet()) {
                if (!existing.getKey().getPath().startsWith("styles/")) {
                    merged.put(existing.getKey(), existing.getValue());
                }
            }
            merged.putAll(styled);
            CivitasData.setBuildings(merged);
            CivitasData.setStylePacks(packs);
            Civitas.LOGGER.info("Civitas style packs: {} packs, {} styled blueprints, {} failed",
                    packs.size(), styled.size(), failed);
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
