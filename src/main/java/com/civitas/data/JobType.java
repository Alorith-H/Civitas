package com.civitas.data;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.resources.ResourceLocation;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** A data-pack defined job. */
public final class JobType {
    public enum Action {
        FARM,
        BUILD,
        HAUL,
        MINE,
        LUMBER,
        MERCHANT
    }

    private final ResourceLocation id;
    private final String name;
    private final String description;
    private final ResourceLocation building;
    private final Action action;
    private final int workInterval;
    private final Map<String, Integer> produce;

    private JobType(ResourceLocation id, String name, String description, ResourceLocation building,
                    Action action, int workInterval, Map<String, Integer> produce) {
        this.id = id;
        this.name = name;
        this.description = description;
        this.building = building;
        this.action = action;
        this.workInterval = workInterval;
        this.produce = produce;
    }

    public static JobType parse(ResourceLocation id, JsonObject json) {
        String name = json.has("name") ? json.get("name").getAsString() : id.getPath();
        String description = json.has("description") ? json.get("description").getAsString() : "";
        ResourceLocation building = ResourceLocation.tryParse(
                json.has("building") ? json.get("building").getAsString() : "civitas:farm");
        if (building == null) {
            building = ResourceLocation.fromNamespaceAndPath("civitas", "farm");
        }
        String actionName = json.has("action") ? json.get("action").getAsString().toUpperCase() : "FARM";
        Action action;
        try {
            action = Action.valueOf(actionName);
        } catch (IllegalArgumentException ex) {
            action = Action.FARM;
        }
        int workInterval = json.has("work_interval") ? json.get("work_interval").getAsInt() : 80;
        Map<String, Integer> produce = new LinkedHashMap<>();
        JsonObject produceJson = json.getAsJsonObject("produces");
        if (produceJson != null) {
            for (Map.Entry<String, JsonElement> entry : produceJson.entrySet()) {
                int count = entry.getValue().getAsInt();
                if (count > 0) {
                    produce.put(entry.getKey(), count);
                }
            }
        }
        return new JobType(id, name, description, building, action, Math.max(20, workInterval),
                Collections.unmodifiableMap(produce));
    }

    public ResourceLocation id() {
        return id;
    }

    public String name() {
        return name;
    }

    public String description() {
        return description;
    }

    public ResourceLocation building() {
        return building;
    }

    public Action action() {
        return action;
    }

    public int workInterval() {
        return workInterval;
    }

    public Map<String, Integer> produce() {
        return produce;
    }
}
