package com.civitas.data;

import com.google.gson.JsonObject;

/**
 * MineColonies-inspired colony style pack metadata.
 * Blueprints live under {@code data/civitas/styles/<id>/}.
 */
public final class ColonyStylePack {
    private final String id;
    private final String name;
    private final String description;
    private final int weight;

    public ColonyStylePack(String id, String name, String description, int weight) {
        this.id = id;
        this.name = name == null || name.isBlank() ? id : name;
        this.description = description == null ? "" : description;
        this.weight = Math.max(1, weight);
    }

    public static ColonyStylePack parse(String id, JsonObject json) {
        String name = json.has("name") ? json.get("name").getAsString() : id;
        String description = json.has("description") ? json.get("description").getAsString() : "";
        int weight = json.has("weight") ? Math.max(1, json.get("weight").getAsInt()) : 10;
        return new ColonyStylePack(id, name, description, weight);
    }

    public String id() {
        return id;
    }

    public String name() {
        return name;
    }

    public String description() {
        return description;
    }

    public int weight() {
        return weight;
    }
}
