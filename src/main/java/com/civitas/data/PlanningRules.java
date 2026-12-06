package com.civitas.data;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Data-driven planning/approval tuning loaded from data/civitas/planning/rules.json. */
public final class PlanningRules {
    private final int territoryRadius;
    private final int minDistanceFromHall;
    private final int minDistanceBetweenBuildings;
    private final int flatnessTolerance;
    private final int planIntervalTicks;
    private final int maxPendingProposals;
    private final int housingBuffer;
    private final int foodReservePerCitizen;
    private final int autoApproveDelayTicks;
    private final Set<String> foods;
    private final int housingWeight;
    private final int foodWeight;
    private final int storageWeight;
    private final int builderWeight;
    private final String currencyItem;
    private final int wageAmount;
    private final int landPricePerBlock;
    private final int innNightlyRateDefault;
    private final int openingFundsMin;
    private final int openingFundsMax;
    private final int starterTreasury;
    private final int foodBudgetDays;
    private final int aspirationRadius;
    private final int marketTargetStock;
    private final double marketPriceRange;
    private final int maxLogsPerTrip;
    private final Map<String, Integer> marketGoods;

    private PlanningRules(int territoryRadius, int minDistanceFromHall, int minDistanceBetweenBuildings,
                          int flatnessTolerance, int planIntervalTicks, int maxPendingProposals,
                          int housingBuffer, int foodReservePerCitizen, int autoApproveDelayTicks,
                          Set<String> foods, int housingWeight, int foodWeight, int storageWeight,
                          int builderWeight, String currencyItem, int wageAmount, int landPricePerBlock,
                          int innNightlyRateDefault, int openingFundsMin, int openingFundsMax,
                          int starterTreasury, int foodBudgetDays, int aspirationRadius,
                          int marketTargetStock, double marketPriceRange, int maxLogsPerTrip,
                          Map<String, Integer> marketGoods) {
        this.territoryRadius = territoryRadius;
        this.minDistanceFromHall = minDistanceFromHall;
        this.minDistanceBetweenBuildings = minDistanceBetweenBuildings;
        this.flatnessTolerance = flatnessTolerance;
        this.planIntervalTicks = planIntervalTicks;
        this.maxPendingProposals = maxPendingProposals;
        this.housingBuffer = housingBuffer;
        this.foodReservePerCitizen = foodReservePerCitizen;
        this.autoApproveDelayTicks = autoApproveDelayTicks;
        this.foods = foods;
        this.housingWeight = housingWeight;
        this.foodWeight = foodWeight;
        this.storageWeight = storageWeight;
        this.builderWeight = builderWeight;
        this.currencyItem = currencyItem;
        this.wageAmount = wageAmount;
        this.landPricePerBlock = landPricePerBlock;
        this.innNightlyRateDefault = innNightlyRateDefault;
        this.openingFundsMin = openingFundsMin;
        this.openingFundsMax = openingFundsMax;
        this.starterTreasury = starterTreasury;
        this.foodBudgetDays = foodBudgetDays;
        this.aspirationRadius = aspirationRadius;
        this.marketTargetStock = marketTargetStock;
        this.marketPriceRange = marketPriceRange;
        this.maxLogsPerTrip = maxLogsPerTrip;
        this.marketGoods = marketGoods;
    }

    public static PlanningRules defaults() {
        Map<String, Integer> goods = new LinkedHashMap<>();
        goods.put("minecraft:bread", 4);
        goods.put("minecraft:wheat", 3);
        goods.put("minecraft:carrot", 3);
        goods.put("minecraft:potato", 2);
        goods.put("minecraft:apple", 6);
        goods.put("minecraft:cooked_beef", 48);
        goods.put("minecraft:oak_log", 18);
        goods.put("minecraft:coal", 12);
        goods.put("minecraft:iron_ingot", 55);
        return new PlanningRules(64, 9, 4, 2, 400, 3, 2, 3, 100,
                Set.of("minecraft:bread", "minecraft:wheat", "minecraft:carrot", "minecraft:potato",
                        "minecraft:apple", "minecraft:cooked_beef", "minecraft:cooked_porkchop",
                        "minecraft:cooked_chicken", "minecraft:cooked_mutton", "minecraft:baked_potato"),
                100, 85, 55, 70, "civitas:note_1", 120, 80, 40, 5000, 50000, 500000, 14, 24,
                24, 0.55D, 8, Collections.unmodifiableMap(goods));
    }

    public static PlanningRules parse(JsonObject json) {
        PlanningRules d = defaults();
        int territoryRadius = integer(json, "territory_radius", d.territoryRadius);
        int minDistanceFromHall = integer(json, "min_distance_from_hall", d.minDistanceFromHall);
        int minDistanceBetween = integer(json, "min_distance_between_buildings", d.minDistanceBetweenBuildings);
        int flatness = integer(json, "flatness_tolerance", d.flatnessTolerance);
        int planInterval = integer(json, "plan_interval_ticks", d.planIntervalTicks);
        int maxPending = integer(json, "max_pending_proposals", d.maxPendingProposals);
        int housingBuffer = integer(json, "housing_buffer", d.housingBuffer);
        int foodReserve = integer(json, "food_reserve_per_citizen", d.foodReservePerCitizen);
        int autoDelay = integer(json, "auto_approve_delay_ticks", d.autoApproveDelayTicks);
        int housingWeight = integer(json, "housing_weight", d.housingWeight);
        int foodWeight = integer(json, "food_weight", d.foodWeight);
        int storageWeight = integer(json, "storage_weight", d.storageWeight);
        int builderWeight = integer(json, "builder_weight", d.builderWeight);
        String currencyItem = json.has("currency_item")
                ? json.get("currency_item").getAsString() : d.currencyItem;
        int wageAmount = integer(json, "wage_amount", d.wageAmount);
        int landPrice = integer(json, "land_price_per_block", d.landPricePerBlock);
        int innRate = integer(json, "inn_nightly_rate_default", d.innNightlyRateDefault);
        int openMin = integer(json, "opening_funds_min", d.openingFundsMin);
        int openMax = integer(json, "opening_funds_max", d.openingFundsMax);
        int starterTreasury = integer(json, "starter_treasury", d.starterTreasury);
        int foodBudgetDays = integer(json, "food_budget_days", d.foodBudgetDays);
        int aspirationRadius = integer(json, "aspiration_radius", d.aspirationRadius);
        int marketTarget = integer(json, "market_target_stock", d.marketTargetStock);
        double priceRange = json.has("market_price_range")
                ? json.get("market_price_range").getAsDouble() : d.marketPriceRange;
        int maxLogs = integer(json, "max_logs_per_trip", d.maxLogsPerTrip);
        Map<String, Integer> marketGoods = new LinkedHashMap<>(d.marketGoods);
        JsonObject goodsJson = json.getAsJsonObject("market_goods");
        if (goodsJson != null) {
            marketGoods.clear();
            for (Map.Entry<String, JsonElement> entry : goodsJson.entrySet()) {
                int base = entry.getValue().getAsInt();
                if (base > 0) {
                    marketGoods.put(entry.getKey(), base);
                }
            }
        }
        Set<String> foods = new LinkedHashSet<>(d.foods);
        JsonArray foodArray = json.getAsJsonArray("foods");
        if (foodArray != null && !foodArray.isEmpty()) {
            foods.clear();
            for (var element : foodArray) {
                foods.add(element.getAsString());
            }
        }
        if (openMax < openMin) {
            openMax = openMin;
        }
        return new PlanningRules(
                Math.max(24, territoryRadius),
                Math.max(4, minDistanceFromHall),
                Math.max(1, minDistanceBetween),
                Math.max(0, flatness),
                Math.max(100, planInterval),
                Math.max(1, maxPending),
                Math.max(0, housingBuffer),
                Math.max(1, foodReserve),
                Math.max(0, autoDelay),
                Collections.unmodifiableSet(foods),
                Math.max(0, housingWeight),
                Math.max(0, foodWeight),
                Math.max(0, storageWeight),
                Math.max(0, builderWeight),
                currencyItem == null || currencyItem.isBlank() ? "civitas:note_1" : currencyItem,
                Math.max(0, wageAmount),
                Math.max(1, landPrice),
                Math.max(1, innRate),
                Math.max(0, openMin),
                Math.max(0, openMax),
                Math.max(0, starterTreasury),
                Math.max(3, foodBudgetDays),
                Math.max(8, aspirationRadius),
                Math.max(1, marketTarget),
                Math.max(0.05D, Math.min(3.0D, priceRange)),
                Math.max(1, maxLogs),
                Collections.unmodifiableMap(marketGoods));
    }

    private static int integer(JsonObject json, String key, int fallback) {
        return json.has(key) ? json.get(key).getAsInt() : fallback;
    }

    public int territoryRadius() {
        return territoryRadius;
    }

    public int minDistanceFromHall() {
        return minDistanceFromHall;
    }

    public int minDistanceBetweenBuildings() {
        return minDistanceBetweenBuildings;
    }

    public int flatnessTolerance() {
        return flatnessTolerance;
    }

    public int planIntervalTicks() {
        return planIntervalTicks;
    }

    public int maxPendingProposals() {
        return maxPendingProposals;
    }

    public int housingBuffer() {
        return housingBuffer;
    }

    public int foodReservePerCitizen() {
        return foodReservePerCitizen;
    }

    public int autoApproveDelayTicks() {
        return autoApproveDelayTicks;
    }

    public Set<String> foods() {
        return foods;
    }

    public int housingWeight() {
        return housingWeight;
    }

    public int foodWeight() {
        return foodWeight;
    }

    public int storageWeight() {
        return storageWeight;
    }

    public int builderWeight() {
        return builderWeight;
    }

    public String currencyItem() {
        return currencyItem;
    }

    public int wageAmount() {
        return wageAmount;
    }

    public int landPricePerBlock() {
        return landPricePerBlock;
    }

    public int innNightlyRateDefault() {
        return innNightlyRateDefault;
    }

    public int openingFundsMin() {
        return openingFundsMin;
    }

    public int openingFundsMax() {
        return openingFundsMax;
    }

    public int starterTreasury() {
        return starterTreasury;
    }

    public int foodBudgetDays() {
        return foodBudgetDays;
    }

    public int aspirationRadius() {
        return aspirationRadius;
    }

    public int marketTargetStock() {
        return marketTargetStock;
    }

    public double marketPriceRange() {
        return marketPriceRange;
    }

    public int maxLogsPerTrip() {
        return maxLogsPerTrip;
    }

    public Map<String, Integer> marketGoods() {
        return marketGoods;
    }

    public boolean isFood(String itemId) {
        return foods.contains(itemId);
    }
}
