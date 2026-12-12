package com.civitas.town;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.entity.StructureBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.neoforged.fml.loading.FMLPaths;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Writes the structure a player is looking at as a Civitas layer JSON file.
 * The structure block's saved area is the source, so a person can build by
 * hand and export it instead of editing a box in code.
 */
public final class BlueprintCapture {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private BlueprintCapture() {
    }

    public static int capture(ServerPlayer player) {
        HitResult hit = player.pick(6.0D, 0.0F, false);
        if (!(hit instanceof BlockHitResult blockHit)) {
            TownManager.msg(player, "§c请看着一个结构方块。");
            return 0;
        }
        if (!(player.level().getBlockEntity(blockHit.getBlockPos()) instanceof StructureBlockEntity structure)) {
            TownManager.msg(player, "§c准星上不是结构方块。先放结构方块，框住手工建筑，再执行 /civitas capture。");
            return 0;
        }
        BlockPos origin = structure.getBlockPos().offset(structure.getStructurePos());
        BlockPos size = new BlockPos(structure.getStructureSize());
        int sx = Math.abs(size.getX());
        int sy = Math.abs(size.getY());
        int sz = Math.abs(size.getZ());
        if (sx < 1 || sy < 1 || sz < 1 || sx > 48 || sy > 32 || sz > 48) {
            TownManager.msg(player, "§c结构尺寸需要在 1..48 × 1..32 × 1..48。");
            return 0;
        }
        Map<String, Character> palette = new LinkedHashMap<>();
        palette.put("minecraft:air", '.');
        char next = 'A';
        String[][] layers = new String[sy][sz];
        for (int y = 0; y < sy; y++) {
            for (int z = 0; z < sz; z++) {
                StringBuilder row = new StringBuilder(sx);
                for (int x = 0; x < sx; x++) {
                    BlockPos pos = origin.offset(
                            size.getX() < 0 ? -x : x,
                            size.getY() < 0 ? -y : y,
                            size.getZ() < 0 ? -z : z);
                    BlockState state = player.level().getBlockState(pos);
                    String id = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                    Character ch = palette.get(id);
                    if (ch == null) {
                        if (next > 'Z' && next < 'a') {
                            next = 'a';
                        }
                        if (next > 'z') {
                            TownManager.msg(player, "§c方块种类超过可用字符。");
                            return 0;
                        }
                        ch = next++;
                        if (ch == '.') {
                            ch = next++;
                        }
                        palette.put(id, ch);
                    }
                    row.append(ch);
                }
                layers[y][z] = row.toString();
            }
        }
        JsonObject json = new JsonObject();
        String name = structure.getStructureName();
        json.addProperty("name", name == null || name.isBlank() ? "手工蓝图" : name);
        json.addProperty("description", "由结构方块导出，请再补 kind、门和室内。");
        json.addProperty("category", "misc");
        json.add("size", GSON.toJsonTree(new int[]{sx, sy, sz}));
        JsonObject pal = new JsonObject();
        for (Map.Entry<String, Character> entry : palette.entrySet()) {
            if (entry.getValue() == '.') {
                continue;
            }
            pal.addProperty(String.valueOf(entry.getValue()), entry.getKey());
        }
        json.add("palette", pal);
        json.add("layers", GSON.toJsonTree(layers));
        try {
            Path dir = FMLPaths.GAMEDIR.get().resolve("civitas-blueprints");
            Files.createDirectories(dir);
            String fileName = (name == null || name.isBlank() ? "capture" : name.replace(':', '_')) + ".json";
            Path out = dir.resolve(fileName);
            Files.writeString(out, GSON.toJson(json), StandardCharsets.UTF_8);
            TownManager.msg(player, "§a已导出蓝图：" + out);
            return 1;
        } catch (Exception ex) {
            TownManager.msg(player, "§c导出失败：" + ex.getMessage());
            return 0;
        }
    }
}
