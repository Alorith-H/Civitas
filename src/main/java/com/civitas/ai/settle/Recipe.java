package com.civitas.ai.settle;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * A deliberately tiny recipe table entry. Inputs and fuel are consumed; outputs
 * and remainders are produced. The prototype ships with no built-in recipes, so
 * tests must register exactly the conversion they exercise.
 */
public record Recipe(
        String id,
        Map<String, Integer> inputs,
        Map<String, Integer> fuel,
        Map<String, Integer> outputs,
        Map<String, Integer> remainders) {

    public Recipe {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("recipe id must not be blank");
        }
        inputs = normalize(inputs, "inputs");
        fuel = normalize(fuel, "fuel");
        outputs = normalize(outputs, "outputs");
        remainders = normalize(remainders, "remainders");
        if (outputs.isEmpty()) {
            throw new IllegalArgumentException("recipe must produce at least one output");
        }
    }

    public static Recipe of(String id, Map<String, Integer> inputs,
                            Map<String, Integer> outputs) {
        return new Recipe(id, inputs, Map.of(), outputs, Map.of());
    }

    public static Recipe of(String id, Map<String, Integer> inputs,
                            Map<String, Integer> fuel, Map<String, Integer> outputs,
                            Map<String, Integer> remainders) {
        return new Recipe(id, inputs, fuel, outputs, remainders);
    }

    private static Map<String, Integer> normalize(Map<String, Integer> source, String name) {
        Objects.requireNonNull(source, name);
        Map<String, Integer> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : source.entrySet()) {
            String item = entry.getKey();
            Integer count = entry.getValue();
            if (item == null || item.isBlank()) {
                throw new IllegalArgumentException(name + " contains a blank item id");
            }
            if (count == null || count <= 0) {
                throw new IllegalArgumentException(name + " count for " + item + " must be positive");
            }
            copy.put(item, count);
        }
        return Map.copyOf(copy);
    }
}
