package com.yumo233.mcadb.builtin;

import com.yumo233.mcadb.api.Param;
import com.yumo233.mcadb.api.ScaffoldApi;
import com.yumo233.mcadb.api.ScaffoldFunction;
import com.yumo233.mcadb.core.CapabilityGateway;
import com.yumo233.mcadb.core.FunctionRegistry;
import com.yumo233.mcadb.core.ScaffoldServer;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * {@code mc.*} 内置函数：读方块 / 写方块 / 批量填充 / 查实体 / 查玩家 / 传送。
 *
 * <p>全部在服务端主世界（{@code minecraft:overworld}）上操作；v1 不带 dimension 参数。
 * 所有函数的返回值都是普通 Map，交给 {@link FunctionRegistry#normalize(Object)} 归一化。
 */
public final class WorldFunctions {

    /** {@code mc.fill} 单次最多改多少个方块（防止 AI 一次点歪把整片地图填了）。 */
    private static final int MAX_FILL_VOLUME = 4096;

    /** 单次查询最多返回多少实体。 */
    private static final int MAX_ENTITIES = 100;

    private WorldFunctions() {
    }

    public static void registerAll(FunctionRegistry registry) {
        ScaffoldApi.registerBuiltin("mc.getBlock", "读取某个坐标的方块 id、方块状态属性和生物群系",
                List.of(Param.intParam("x"), Param.intParam("y"), Param.intParam("z")),
                args -> getBlock((Integer) args.get("x"), (Integer) args.get("y"), (Integer) args.get("z")));

        ScaffoldApi.registerBuiltin("mc.setBlock", "把某个坐标的方块替换掉，返回原来的方块 id",
                List.of(Param.intParam("x"), Param.intParam("y"), Param.intParam("z"),
                        Param.stringParam("block")),
                args -> setBlock((Integer) args.get("x"), (Integer) args.get("y"), (Integer) args.get("z"),
                        (String) args.get("block")));

        ScaffoldApi.registerBuiltin("mc.fill", "用同一种方块填充一个长方体区域（最多 4096 个方块），返回改动数量",
                List.of(Param.intParam("x1"), Param.intParam("y1"), Param.intParam("z1"),
                        Param.intParam("x2"), Param.intParam("y2"), Param.intParam("z2"),
                        Param.stringParam("block")),
                args -> fill(
                        (Integer) args.get("x1"), (Integer) args.get("y1"), (Integer) args.get("z1"),
                        (Integer) args.get("x2"), (Integer) args.get("y2"), (Integer) args.get("z2"),
                        (String) args.get("block")));

        ScaffoldApi.registerBuiltin("mc.getEntities", "查询以 (x,y,z) 为中心、radius 半径内的实体，最多返回 100 个",
                List.of(Param.intParam("x"), Param.intParam("y"), Param.intParam("z"),
                        Param.doubleParam("radius", 16.0),
                        Param.stringParam("type", null)),
                args -> getEntities((Integer) args.get("x"), (Integer) args.get("y"), (Integer) args.get("z"),
                        ((Number) args.get("radius")).doubleValue(), (String) args.get("type")));

        ScaffoldApi.registerBuiltin("mc.getPlayers", "列出所有在线玩家的位置、血量和饥饿值",
                List.of(),
                args -> getPlayers());

        ScaffoldApi.registerBuiltin("mc.teleportPlayer", "把指定玩家传送到某个坐标",
                List.of(Param.stringParam("name"),
                        Param.doubleParam("x"), Param.doubleParam("y"), Param.doubleParam("z")),
                args -> teleportPlayer((String) args.get("name"),
                        ((Number) args.get("x")).doubleValue(),
                        ((Number) args.get("y")).doubleValue(),
                        ((Number) args.get("z")).doubleValue()));

        ScaffoldApi.registerBuiltin("mc.rollback", "按 undoKey 逆序回放该键下登记的恢复动作，把编辑操作改回去",
                List.of(Param.stringParam("undoKey")),
                args -> {
                    String key = (String) args.get("undoKey");
                    int restored = CapabilityGateway.instance().rollback(key);
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("ok", true);
                    out.put("restored", restored);
                    return out;
                });

        ScaffoldApi.registerBuiltin("mc.setBlocks", "把一个长方体区域整体填成同一种方块（最多 32768 格），可选 undoKey 回滚",
                List.of(Param.intParam("x1"), Param.intParam("y1"), Param.intParam("z1"),
                        Param.intParam("x2"), Param.intParam("y2"), Param.intParam("z2"),
                        Param.stringParam("block"), Param.stringParam("undoKey", null)),
                args -> setBlocks((Integer) args.get("x1"), (Integer) args.get("y1"), (Integer) args.get("z1"),
                        (Integer) args.get("x2"), (Integer) args.get("y2"), (Integer) args.get("z2"),
                        (String) args.get("block"), (String) args.get("undoKey")));

        ScaffoldApi.registerBuiltin("mc.replace", "把一个长方体区域内某种方块批量替换成另一种（最多 65536 格），可选 undoKey 回滚",
                List.of(Param.intParam("x1"), Param.intParam("y1"), Param.intParam("z1"),
                        Param.intParam("x2"), Param.intParam("y2"), Param.intParam("z2"),
                        Param.stringParam("fromBlock"), Param.stringParam("toBlock"),
                        Param.stringParam("undoKey", null)),
                args -> replace((Integer) args.get("x1"), (Integer) args.get("y1"), (Integer) args.get("z1"),
                        (Integer) args.get("x2"), (Integer) args.get("y2"), (Integer) args.get("z2"),
                        (String) args.get("fromBlock"), (String) args.get("toBlock"),
                        (String) args.get("undoKey")));

        ScaffoldApi.registerBuiltin("mc.clone", "把一个长方体区域复制到目标角（源与目标同尺寸，最多 32768 格），可选 undoKey 回滚",
                List.of(Param.intParam("x1"), Param.intParam("y1"), Param.intParam("z1"),
                        Param.intParam("x2"), Param.intParam("y2"), Param.intParam("z2"),
                        Param.intParam("toX"), Param.intParam("toY"), Param.intParam("toZ"),
                        Param.stringParam("undoKey", null)),
                args -> clone((Integer) args.get("x1"), (Integer) args.get("y1"), (Integer) args.get("z1"),
                        (Integer) args.get("x2"), (Integer) args.get("y2"), (Integer) args.get("z2"),
                        (Integer) args.get("toX"), (Integer) args.get("toY"), (Integer) args.get("toZ"),
                        (String) args.get("undoKey")));

        ScaffoldApi.registerBuiltin("mc.spawnEntity", "在某个坐标生成若干实体（最多 64 个），可选 undoKey 回滚",
                List.of(Param.stringParam("entityId"), Param.intParam("x"), Param.intParam("y"), Param.intParam("z"),
                        Param.intParam("count", 1), Param.stringParam("undoKey", null)),
                args -> spawnEntity((String) args.get("entityId"), (Integer) args.get("x"),
                        (Integer) args.get("y"), (Integer) args.get("z"), (Integer) args.get("count"),
                        (String) args.get("undoKey")));
    }

    // ------------------------------------------------------------------
    // 实现
    // ------------------------------------------------------------------

    private static Object getBlock(int x, int y, int z) {
        ServerLevel level = ScaffoldServer.requireLevel();
        if (level == null) {
            return FunctionRegistry.error("no world loaded");
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!level.isLoaded(pos)) {
            return FunctionRegistry.error("chunk not loaded at " + x + "," + y + "," + z);
        }
        BlockState state = level.getBlockState(pos);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("block", BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
        Map<String, Object> properties = new LinkedHashMap<>();
        for (Property<?> property : state.getProperties()) {
            properties.put(property.getName(), propertyValue(state, property));
        }
        out.put("properties", properties);
        Holder<net.minecraft.world.level.biome.Biome> biome = level.getBiome(pos);
        out.put("biome", biome.unwrapKey().map(k -> k.location().toString()).orElse("unknown"));
        return out;
    }

    private static Object setBlock(int x, int y, int z, String blockId) {
        ServerLevel level = ScaffoldServer.requireLevel();
        if (level == null) {
            return FunctionRegistry.error("no world loaded");
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!level.isLoaded(pos)) {
            return FunctionRegistry.error("chunk not loaded at " + x + "," + y + "," + z);
        }
        BlockState newState;
        try {
            newState = parseBlockState(level, blockId);
        } catch (Exception e) {
            return FunctionRegistry.error("invalid block: " + e.getMessage());
        }
        BlockState previous = level.getBlockState(pos);
        level.setBlock(pos, newState, 3);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("previous", BuiltInRegistries.BLOCK.getKey(previous.getBlock()).toString());
        return out;
    }

    private static Object fill(int x1, int y1, int z1, int x2, int y2, int z2, String blockId) {
        ServerLevel level = ScaffoldServer.requireLevel();
        if (level == null) {
            return FunctionRegistry.error("no world loaded");
        }
        int minX = Math.min(x1, x2);
        int minY = Math.min(y1, y2);
        int minZ = Math.min(z1, z2);
        int maxX = Math.max(x1, x2);
        int maxY = Math.max(y1, y2);
        int maxZ = Math.max(z1, z2);
        long volume = (long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
        if (volume > MAX_FILL_VOLUME) {
            return FunctionRegistry.error("fill too large: " + volume + " blocks (max " + MAX_FILL_VOLUME + ")");
        }
        BlockState newState;
        try {
            newState = parseBlockState(level, blockId);
        } catch (Exception e) {
            return FunctionRegistry.error("invalid block: " + e.getMessage());
        }
        int changed = 0;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    cursor.set(x, y, z);
                    if (level.setBlock(cursor, newState, 3)) {
                        changed++;
                    }
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("changed", changed);
        return out;
    }

    /** mc.setBlocks：长方体整体填一种方块，预算 32768 格，带可选回滚。 */
    private static Object setBlocks(int x1, int y1, int z1, int x2, int y2, int z2, String blockId, String undoKey) {
        ServerLevel level = ScaffoldServer.requireLevel();
        if (level == null) {
            return FunctionRegistry.error("no world loaded");
        }
        int minX = Math.min(x1, x2);
        int minY = Math.min(y1, y2);
        int minZ = Math.min(z1, z2);
        int maxX = Math.max(x1, x2);
        int maxY = Math.max(y1, y2);
        int maxZ = Math.max(z1, z2);
        long volume = (long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
        Map<String, Object> budget = CapabilityGateway.checkBudget("mc.setBlocks", volume);
        if (budget != null) {
            return budget;
        }
        BlockState newState;
        try {
            newState = parseBlockState(level, blockId);
        } catch (Exception e) {
            return FunctionRegistry.error("invalid block: " + e.getMessage());
        }
        int changed = 0;
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos at = new BlockPos(x, y, z);
                    if (!level.isLoaded(at)) {
                        continue;
                    }
                    BlockState old = level.getBlockState(at);
                    if (level.setBlock(at, newState, 3)) {
                        changed++;
                        if (undoKey != null) {
                            CapabilityGateway.instance().recordUndo(undoKey,
                                () -> level.setBlock(at, old, 3));
                        }
                    }
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("changed", changed);
        return out;
    }

    /** mc.replace：长方体区域内按方块类型批量替换，预算 65536 格，带可选回滚。 */
    private static Object replace(int x1, int y1, int z1, int x2, int y2, int z2,
                                 String fromBlockId, String toBlockId, String undoKey) {
        ServerLevel level = ScaffoldServer.requireLevel();
        if (level == null) {
            return FunctionRegistry.error("no world loaded");
        }
        int minX = Math.min(x1, x2);
        int minY = Math.min(y1, y2);
        int minZ = Math.min(z1, z2);
        int maxX = Math.max(x1, x2);
        int maxY = Math.max(y1, y2);
        int maxZ = Math.max(z1, z2);
        long volume = (long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
        Map<String, Object> budget = CapabilityGateway.checkBudget("mc.replace", volume);
        if (budget != null) {
            return budget;
        }
        BlockState fromState;
        try {
            fromState = parseBlockState(level, fromBlockId);
        } catch (Exception e) {
            return FunctionRegistry.error("invalid from block: " + e.getMessage());
        }
        BlockState toState;
        try {
            toState = parseBlockState(level, toBlockId);
        } catch (Exception e) {
            return FunctionRegistry.error("invalid to block: " + e.getMessage());
        }
        int changed = 0;
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos at = new BlockPos(x, y, z);
                    if (!level.isLoaded(at)) {
                        continue;
                    }
                    BlockState old = level.getBlockState(at);
                    if (!old.getBlock().equals(fromState.getBlock())) {
                        continue;
                    }
                    if (level.setBlock(at, toState, 3)) {
                        changed++;
                        if (undoKey != null) {
                            CapabilityGateway.instance().recordUndo(undoKey,
                                () -> level.setBlock(at, old, 3));
                        }
                    }
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("changed", changed);
        return out;
    }

    /** mc.clone：长方体复制到目标角（源与目标同尺寸），预算 32768 格，带可选回滚。 */
    private static Object clone(int x1, int y1, int z1, int x2, int y2, int z2,
                               int toX, int toY, int toZ, String undoKey) {
        ServerLevel level = ScaffoldServer.requireLevel();
        if (level == null) {
            return FunctionRegistry.error("no world loaded");
        }
        int minX = Math.min(x1, x2);
        int minY = Math.min(y1, y2);
        int minZ = Math.min(z1, z2);
        int maxX = Math.max(x1, x2);
        int maxY = Math.max(y1, y2);
        int maxZ = Math.max(z1, z2);
        long volume = (long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
        Map<String, Object> budget = CapabilityGateway.checkBudget("mc.clone", volume);
        if (budget != null) {
            return budget;
        }
        int dx = toX - minX;
        int dy = toY - minY;
        int dz = toZ - minZ;
        int changed = 0;
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos src = new BlockPos(x, y, z);
                    BlockPos dst = new BlockPos(x + dx, y + dy, z + dz);
                    if (!level.isLoaded(src) || !level.isLoaded(dst)) {
                        continue;
                    }
                    BlockState old = level.getBlockState(dst);
                    BlockState source = level.getBlockState(src);
                    if (level.setBlock(dst, source, 3)) {
                        changed++;
                        if (undoKey != null) {
                            CapabilityGateway.instance().recordUndo(undoKey,
                                () -> level.setBlock(dst, old, 3));
                        }
                    }
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("changed", changed);
        return out;
    }

    /** mc.spawnEntity：坐标生成 count 个实体，预算 64 个，带可选回滚。 */
    private static Object spawnEntity(String entityId, int x, int y, int z, int count, String undoKey) {
        ServerLevel level = ScaffoldServer.requireLevel();
        if (level == null) {
            return FunctionRegistry.error("no world loaded");
        }
        if (entityId == null || entityId.isBlank()) {
            return FunctionRegistry.error("entity id is empty");
        }
        if (count < 0) {
            return FunctionRegistry.error("count must be >= 0, got " + count);
        }
        Map<String, Object> budget = CapabilityGateway.checkBudget("mc.spawnEntity", count);
        if (budget != null) {
            return budget;
        }
        Optional<EntityType<?>> resolved = EntityType.byString(entityId.trim());
        if (resolved.isEmpty()) {
            return FunctionRegistry.error("unknown entity: " + entityId);
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!level.isLoaded(pos)) {
            return FunctionRegistry.error("chunk not loaded at " + x + "," + y + "," + z);
        }
        EntityType<?> type = resolved.get();
        int spawned = 0;
        for (int i = 0; i < count; i++) {
            Entity entity = type.spawn(level, pos, MobSpawnType.COMMAND);
            if (entity == null) {
                break;
            }
            spawned++;
            if (undoKey != null) {
                Entity removed = entity;
                CapabilityGateway.instance().recordUndo(undoKey, removed::discard);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("spawned", spawned);
        return out;
    }
    private static Object getEntities(int x, int y, int z, double radius, String type) {
        ServerLevel level = ScaffoldServer.requireLevel();
        if (level == null) {
            return FunctionRegistry.error("no world loaded");
        }
        if (radius <= 0 || radius > 256) {
            return FunctionRegistry.error("radius must be in (0, 256], got " + radius);
        }
        AABB box = new AABB(x, y, z, x + 1.0, y + 1.0, z + 1.0).inflate(radius);
        List<Entity> found = level.getEntitiesOfClass(Entity.class, box, e -> matchesType(e.getType(), type));
        found.sort(Comparator.comparingDouble(e -> e.distanceToSqr(x + 0.5, y + 0.5, z + 0.5)));
        List<Map<String, Object>> entities = new ArrayList<>();
        for (Entity entity : found) {
            if (entities.size() >= MAX_ENTITIES) {
                break;
            }
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("uuid", entity.getUUID().toString());
            one.put("type", BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString());
            one.put("x", round(entity.getX()));
            one.put("y", round(entity.getY()));
            one.put("z", round(entity.getZ()));
            entities.add(one);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("entities", entities);
        out.put("truncated", found.size() > MAX_ENTITIES);
        return out;
    }

    private static Object getPlayers() {
        net.minecraft.server.MinecraftServer server = ScaffoldServer.server();
        if (server == null) {
            return FunctionRegistry.error("no world loaded");
        }
        List<Map<String, Object>> players = new ArrayList<>();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("name", player.getGameProfile().getName());
            one.put("uuid", player.getUUID().toString());
            one.put("x", round(player.getX()));
            one.put("y", round(player.getY()));
            one.put("z", round(player.getZ()));
            one.put("dimension", player.level().dimension().location().toString());
            one.put("health", player.getHealth());
            one.put("food", player.getFoodData().getFoodLevel());
            players.add(one);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("players", players);
        return out;
    }

    private static Object teleportPlayer(String name, double x, double y, double z) {
        net.minecraft.server.MinecraftServer server = ScaffoldServer.server();
        if (server == null) {
            return FunctionRegistry.error("no world loaded");
        }
        ServerPlayer player = server.getPlayerList().getPlayerByName(name);
        if (player == null) {
            return FunctionRegistry.error("no such player: " + name);
        }
        player.teleportTo(x, y, z);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("name", player.getGameProfile().getName());
        return out;
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    /**
     * 按 {@code minecraft:stone}、{@code stone}、{@code minecraft:oak_stairs[facing=east]}
     * 这些写法解析方块状态。走原版的 {@link BlockStateParser}，和 {@code /setblock} 完全一致。
     */
    private static BlockState parseBlockState(ServerLevel level, String text) throws Exception {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("block id is empty");
        }
        HolderLookup<Block> lookup = level.registryAccess()
                .registryOrThrow(Registries.BLOCK)
                .asLookup();
        BlockStateParser.BlockResult result = BlockStateParser.parseForBlock(lookup, text.trim(), false);
        return result.blockState();
    }

    private static boolean matchesType(EntityType<?> actual, String wanted) {
        if (wanted == null || wanted.isBlank() || wanted.equals("*")) {
            return true;
        }
        var key = BuiltInRegistries.ENTITY_TYPE.getKey(actual);
        String id = key == null ? "" : key.toString();
        String needle = wanted.trim().toLowerCase(Locale.ROOT);
        return id.equals(needle)
                || id.equals("minecraft:" + needle)
                || key != null && key.getPath().equals(needle);
    }

    private static <T extends Comparable<T>> String propertyValue(BlockState state, Property<T> property) {
        return property.getName(state.getValue(property));
    }

    private static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}