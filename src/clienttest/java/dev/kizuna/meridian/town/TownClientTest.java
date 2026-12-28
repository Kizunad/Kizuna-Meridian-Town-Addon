package dev.kizuna.meridian.town;

import dev.kizuna.meridian.town.layout.TownLayout;
import dev.kizuna.meridian.town.layout.TownTerrace;
import dev.kizuna.meridian.town.world.TownBuilding;
import dev.kizuna.meridian.town.world.TownGround;
import dev.kizuna.meridian.town.world.TownLamp;
import dev.kizuna.meridian.town.world.TownSites;
import dev.kizuna.meridian.town.world.TownStructure;
import dev.kizuna.meridian.wildhouses.api.WildHouse;
import dev.kizuna.meridian.wildhouses.api.WildSettlement;
import dev.kizuna.meridian.wildhouses.api.WildSettlements;
import dev.kizuna.meridian.wildhouses.world.SettlementGroundwork;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.SpawnPlacementTypes;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;

/**
 * 真实地形里的镇（{@code -Ptown.seed=种子 -Ptown.frames=目录}）：到镇上等它落好，录五段帧：
 * aerial 绕镇一圈、street 从城门外走进大街到客栈门口（street-night 是夜里同一条路）、npc 跟着一个村民从街上走进客栈上楼到床边、night 夜里绕客栈一圈。
 * 每座的屋基、大街坡度写进 town-client.txt。{@code -Ptown.scenes=rural} 不去镇上，改拍附近的几座庄子（{@link RuralFilm}）；{@code homes} 进各种民居屋里看摆件。
 */
public final class TownClientTest implements FabricClientGameTest {
    private static final long SEED = Long.getLong("meridian.town.seed", 20261222L);
    private static final int WIDTH = 960;
    private static final int HEIGHT = 540;
    /** 渲染距离：再大，服务端按圆角发区块，等区块渲染等不齐。 */
    private static final int DISTANCE = 12;
    private static final int RENDER_TIMEOUT = 1200;
    private static final int PLACE_TIMEOUT = 20 * 60 * 10;
    private static final double EYE = 1.62;
    /** 走路每帧几格（20 帧一秒）。 */
    private static final double STEP = 0.24;
    private static final int LOOK = 24;
    private static final int NPC_TIMEOUT = 1500;

    /** 只拍这几段（逗号隔开）；空着就全拍。检查一样不少，只少拍片。 */
    private static final List<String> SCENES = List.of(System.getProperty("meridian.town.scenes", "").split(","));

    final StringBuilder report = new StringBuilder("种子 " + SEED + "\n");
    private final Path frames = Path.of(System.getProperty("meridian.town.frames", "frames"));

    /** 旧档目录（{@code -Ptown.save=}）：给了就把这份存档拷进来打开，不建新世界。 */
    private static final String SAVE = System.getProperty("meridian.town.save", "");

    private TestSingleplayerContext open(ClientGameTestContext context) {
        TestSingleplayerContext fresh = context.worldBuilder().setUseConsistentSettings(!SAVE.isEmpty())
                .adjustSettings(settings -> settings.setSeed(Long.toString(SEED))).create();
        if (SAVE.isEmpty()) {
            return fresh;
        }
        // 先建个空世界借它的存档位，再整个换成旧档。
        var slot = fresh.getWorldSave();
        fresh.close();
        Path to = slot.getSaveDirectory();
        Path from = Path.of(SAVE);
        try {
            org.apache.commons.io.FileUtils.cleanDirectory(to.toFile());
            org.apache.commons.io.FileUtils.copyDirectory(from.toFile(), to.toFile(), file -> !file.getName().equals("session.lock"));
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
        report.append("旧档 ").append(from).append('\n');
        return slot.open();
    }

    @Override
    public void runTest(ClientGameTestContext context) {
        try (var world = open(context)) {
            world.getConnection().waitForChunksRender();
            var host = world.getServer();
            for (String command : List.of("gamerule spawn_mobs false", "gamerule spawn_monsters false", "gamerule advance_time false",
                    "gamerule advance_weather false", "time set 4000", "weather clear", "gamemode spectator @a")) {
                host.runCommand(command);
            }
            context.runOnClient(client -> {
                client.gui.setScreen(null);
                client.options.renderDistance().set(DISTANCE);
                client.options.broadcastOptions();
                if (!client.gui.hud.isHidden()) {
                    client.gui.hud.toggle();
                }
            });
            if (SCENES.equals(List.of("counter"))) {
                counters(context, world);
                report.insert(0, "success=true\n");
                write();
                return;
            }
            if (SCENES.equals(List.of("rural"))) {
                new RuralFilm(this, context, world, SEED).run();
                report.insert(0, "success=true\n");
                write();
                return;
            }
            WildSettlement town = arrive(context, world);
            describe(world, town);
            paving(world, town);
            write();
            WildHouse inn = town.houses().stream().filter(house -> house.id().equals("inn")).findFirst().orElseThrow();
            if (wanted("homes")) {
                homes(context, world, town);
            }
            aerial(context, world, town);
            List<Shot> walk = street(world, town, inn);
            film(context, world, "street", walk);
            film(context, world, "lane", lane(world, town));
            yard(context, world, town);
            host.runCommand("time set 18000");
            context.waitTicks(20);
            lamps(world, town);
            film(context, world, "street-night", walk);
            film(context, world, "lane-night", lane(world, town));
            night(context, world, inn);
            crops(world, inn);
            beds(world, town);
            write();
            host.runCommand("time set 4000");
            context.waitTicks(20);
            if (wanted("npc")) {
                npc(context, world, inn);
            }
            if (wanted("board")) {
                board(context, world, town);
            }
            if (wanted("wild")) {
                wild(context, world, town);
            }
            report.insert(0, "success=true\n");
            write();
        }
    }

    void write() {
        try {
            Files.writeString(FabricLoader.getInstance().getGameDir().resolve("town-client.txt"), report.toString());
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    /** 后台挑镇址，过去等镇落地登记、整地清树做完。 */
    private WildSettlement arrive(ClientGameTestContext context, TestSingleplayerContext world) {
        var host = world.getServer();
        long began = System.nanoTime();
        CompletableFuture<Optional<TownSites.Choice>> chosen = host.computeOnServer(server -> {
            ServerLevel level = server.overworld();
            var source = level.getChunkSource();
            return CompletableFuture.supplyAsync(() -> TownSites.choose(level.getSeed(), source.getGenerator(), level, source.randomState(),
                    level.registryAccess()));
        });
        for (int i = 0; i < PLACE_TIMEOUT && !chosen.isDone(); i += 20) {
            context.waitTicks(20);
        }
        TownSites.Choice choice = chosen.join().orElseThrow(() -> new AssertionError("种子 " + SEED + " 没有放得下镇的地方"));
        report.append(String.format(Locale.ROOT, "镇址 %s，地面 %d，挑址 %.1f 秒%n", choice.chunk(), choice.ground(), (System.nanoTime() - began) / 1e9));
        BlockPos center = new BlockPos(choice.chunk().getMiddleBlockX(), choice.ground() + 40, choice.chunk().getMiddleBlockZ());
        host.runCommand("tp @a " + center.getX() + " " + center.getY() + " " + center.getZ());
        Optional<WildSettlement> town = Optional.empty();
        for (int i = 0; i < PLACE_TIMEOUT && town.isEmpty(); i += 20) {
            context.waitTicks(20);
            town = host.computeOnServer(server -> WildSettlements.nearest(server.overworld(), center, TownStructure.KIND));
        }
        WildSettlement placed = town.orElseThrow(() -> new AssertionError("镇没登记"));
        render(world);
        for (int i = 0; i < PLACE_TIMEOUT && !host.computeOnServer(server -> SettlementGroundwork.done(server.overworld(), placed.id())); i += 20) {
            context.waitTicks(20);
        }
        // 零碎、泉眼扫完，再给淌出来的水退干的工夫。
        for (int i = 0; i < PLACE_TIMEOUT && !host.computeOnServer(server -> TownSites.swept(server.overworld())); i += 20) {
            context.waitTicks(20);
        }
        report.append("扫尾").append(host.computeOnServer(server -> TownSites.swept(server.overworld())) ? "做完\n" : "没做完\n");
        context.waitTicks(400);
        return placed;
    }

    /** 每座落在哪、大街最陡一步。 */
    private void describe(TestSingleplayerContext world, WildSettlement town) {
        for (WildHouse house : town.houses()) {
            report.append(house.id()).append(' ').append(house.bounds()).append(" 朝 ").append(house.facing()).append('\n');
        }
        String streets = world.getServer().computeOnServer(server -> {
            ServerLevel level = server.overworld();
            int steep = 0;
            int low = Integer.MAX_VALUE;
            int high = Integer.MIN_VALUE;
            int cx = town.center().getX();
            int cz = town.center().getZ();
            for (boolean alongX : new boolean[] {true, false}) {
                int last = Integer.MIN_VALUE;
                for (int t = 1 - TownLayout.SIDE / 2; t < TownLayout.SIDE / 2; t++) {
                    int x = alongX ? cx + t : cx;
                    int z = alongX ? cz : cz + t;
                    int y = ground(level, x, z);
                    if (town.houses().stream().anyMatch(house -> house.id().startsWith("archway")
                            && house.bounds().isInside(new BlockPos(x, house.bounds().minY(), z)))) {
                        // 牌坊底下量到的是坊顶。
                        last = Integer.MIN_VALUE;
                        continue;
                    }
                    steep += last != Integer.MIN_VALUE && Math.abs(y - last) > 1 ? 1 : 0;
                    low = Math.min(low, y);
                    high = Math.max(high, y);
                    last = y;
                }
            }
            return "大街高 " + low + "–" + high + "，一步过 1 格的 " + steep + " 处\n";
        });
        report.append(streets);
    }

    private static int ground(ServerLevel level, int x, int z) {
        return level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
    }

    private static void render(TestSingleplayerContext world) {
        try {
            world.getConnection().waitForChunksRender(RENDER_TIMEOUT);
        } catch (AssertionError timeout) {
            org.slf4j.LoggerFactory.getLogger(TownMod.MOD_ID).warn("等区块渲染超时，照拍：{}", timeout.getMessage());
        }
    }

    /** 一帧：脚的位置和看的点。 */
    record Shot(double x, double y, double z, double atX, double atY, double atZ) { }

    private static boolean wanted(String scene) {
        return SCENES.contains("") || SCENES.contains("rural") || SCENES.contains(scene) || scene.startsWith("home_") && SCENES.contains("homes");
    }

    void film(ClientGameTestContext context, TestSingleplayerContext world, String name, List<Shot> shots) {
        if (!wanted(name)) {
            report.append(name).append(" 这次没拍\n");
            return;
        }
        Path out = folder(name);
        double yaw = 0;
        double pitch = 0;
        for (int i = 0; i < shots.size(); i++) {
            Shot shot = shots.get(i);
            double dx = shot.atX() - shot.x();
            double dz = shot.atZ() - shot.z();
            double wantYaw = Math.toDegrees(Math.atan2(-dx, dz));
            double wantPitch = Math.toDegrees(-Math.atan2(shot.atY() - shot.y() - EYE, Math.hypot(dx, dz)));
            yaw += Mth.wrapDegrees(wantYaw - yaw) * (i == 0 ? 1 : 0.15);
            pitch += (wantPitch - pitch) * (i == 0 ? 1 : 0.15);
            float shownYaw = (float) yaw;
            float shownPitch = (float) pitch;
            if (i == 0) {
                context.runOnClient(client -> client.player.snapTo(shot.x(), shot.y(), shot.z(), shownYaw, shownPitch));
                context.waitTicks(40);
                render(world);
            }
            Path file = out.resolve(String.format(Locale.ROOT, "frame-%05d.png", i));
            context.runOnClient(client -> {
                client.player.setDeltaMovement(0, 0, 0);
                client.player.snapTo(shot.x(), shot.y(), shot.z(), shownYaw, shownPitch);
                client.player.setYHeadRot(shownYaw);
                ClientFrames.capture(client, file, WIDTH, HEIGHT);
            });
            context.waitTick();
        }
        cut(out);
        report.append(name).append(' ').append(shots.size()).append(" 帧\n");
        write();
    }

    /**
     * 单拍铺子柜台（{@code -Ptown.scenes=counter}，不找镇址）：每座带掌柜站位的铺子单独落一份，掌柜那格站个村民，
     * 人站在柜台外正对面拍一张，再往旁边偏一格拍一张。
     */
    private void counters(ClientGameTestContext context, TestSingleplayerContext world) {
        // 缺省柜台朝北、客人在北边；这几家的柜台朝东西。
        Map<String, Direction> sides = Map.of("tavern", Direction.WEST, "bookshop", Direction.WEST, "tea_a", Direction.WEST, "tea_b", Direction.EAST);
        List<TownBuilding.Model> shops = world.getServer().computeOnServer(server ->
                server.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.STRUCTURE).listElements()
                        .filter(entry -> entry.value() instanceof TownStructure)
                        .flatMap(entry -> ((TownStructure) entry.value()).buildings().stream())
                        .flatMap(building -> building.models().stream()).filter(model -> model.anchors().containsKey("counter")).toList());
        Path out = folder("counter");
        for (int i = 0; i < shops.size(); i++) {
            TownBuilding.Model shop = shops.get(i);
            String name = shop.template().getPath().substring(shop.template().getPath().lastIndexOf('/') + 1);
            BlockPos origin = new BlockPos(i * 64, 200, 0);
            BlockPos keeper = origin.offset(shop.anchors().get("counter").getFirst());
            Direction side = sides.getOrDefault(name, Direction.NORTH);
            world.getServer().runCommand("tp @a " + keeper.getX() + " 230 " + keeper.getZ());
            context.waitTicks(40);
            world.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                var template = level.getStructureManager().get(shop.template()).orElseThrow();
                var size = template.getSize();
                for (BlockPos at : BlockPos.betweenClosed(origin.offset(-4, 0, -4), origin.offset(size.getX() + 3, 0, size.getZ() + 3))) {
                    level.setBlock(at, Blocks.STONE_BRICKS.defaultBlockState(), 2);
                }
                template.placeInWorld(level, origin, origin, new StructurePlaceSettings(), level.getRandom(), 2);
                Villager villager = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
                villager.snapTo(keeper.getX() + 0.5, keeper.getY(), keeper.getZ() + 0.5, side.toYRot(), 0);
                villager.setYHeadRot(side.toYRot());
                villager.setYBodyRot(side.toYRot());
                villager.setNoAi(true);
                level.addFreshEntity(villager);
            });
            context.waitTicks(40);
            for (int step = 0; step < 2; step++) {
                BlockPos stand = keeper.relative(side, 2).relative(side.getClockWise(), step);
                double floor = world.getServer().computeOnServer(server -> floor(server.overworld(), stand));
                double dx = keeper.getX() - stand.getX();
                double dz = keeper.getZ() - stand.getZ();
                float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
                float pitch = (float) Math.toDegrees(-Math.atan2(keeper.getY() + 1.5 - floor - EYE, Math.hypot(dx, dz)));
                context.runOnClient(client -> client.player.snapTo(stand.getX() + 0.5, floor, stand.getZ() + 0.5, yaw, pitch));
                context.waitTicks(20);
                render(world);
                Path file = out.resolve(name + (step == 0 ? "" : "-side") + ".png");
                context.runOnClient(client -> {
                    client.player.setDeltaMovement(0, 0, 0);
                    client.player.snapTo(stand.getX() + 0.5, floor, stand.getZ() + 0.5, yaw, pitch);
                    client.player.setYHeadRot(yaw);
                    ClientFrames.capture(client, file, WIDTH, HEIGHT);
                });
            }
            report.append(name).append(" 柜台两张\n");
        }
    }

    /** 这一格从掌柜脚那层往下，头一处站得住的高度。 */
    private static double floor(ServerLevel level, BlockPos from) {
        for (BlockPos at = from; at.getY() > from.getY() - 4; at = at.below()) {
            var shape = level.getBlockState(at).getCollisionShape(level, at);
            if (!shape.isEmpty()) {
                return at.getY() + shape.max(Direction.Axis.Y);
            }
        }
        throw new AssertionError("客人没处站 " + from);
    }

    Path folder(String name) {
        try {
            return Files.createDirectories(frames.resolve(name));
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    /** 绕 (cx, cz) 转一圈。 */
    static List<Shot> orbit(double cx, double cz, double y, double atY, double radius, int count) {
        List<Shot> shots = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            double angle = Math.TAU * i / count;
            shots.add(new Shot(cx + Math.cos(angle) * radius, y, cz + Math.sin(angle) * radius, cx, atY, cz));
        }
        return shots;
    }

    /** 站在屋里一处原地看一圈。 */
    static List<Shot> pan(BlockPos at, int count) {
        List<Shot> shots = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            double angle = Math.TAU * i / count;
            shots.add(new Shot(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, at.getX() + 0.5 + Math.cos(angle) * 4, at.getY() + 1.1, at.getZ() + 0.5 + Math.sin(angle) * 4));
        }
        return shots;
    }

    /** 每种大小的民居挑一座，白天夜里各在屋里看一圈，看摆件齐不齐。 */
    private void homes(ClientGameTestContext context, TestSingleplayerContext world, WildSettlement town) {
        java.util.Map<String, WildHouse> looks = new java.util.TreeMap<>();
        for (WildHouse house : town.houses()) {
            var box = house.bounds();
            if (house.id().startsWith("home_") && house.anchor("work").isPresent()) {
                looks.putIfAbsent(house.id().split("#")[0] + "-" + Math.min(box.getXSpan(), box.getZSpan()) + "x" + Math.max(box.getXSpan(), box.getZSpan()), house);
            }
        }
        for (var time : java.util.Map.of("day", 4000, "night", 18000).entrySet()) {
            world.getServer().runCommand("time set " + time.getValue());
            context.waitTicks(20);
            looks.forEach((name, house) -> film(context, world, name + "-" + time.getKey(), pan(house.anchor("work").orElseThrow(), 60)));
        }
        report.append("民居 ").append(looks.keySet()).append('\n');
        world.getServer().runCommand("time set 4000");
        context.waitTicks(20);
    }

    private void aerial(ClientGameTestContext context, TestSingleplayerContext world, WildSettlement town) {
        int y = town.center().getY();
        film(context, world, "aerial", orbit(town.center().getX(), town.center().getZ(), y + 62, y, 105, 240));
    }

    private void night(ClientGameTestContext context, TestSingleplayerContext world, WildHouse inn) {
        var box = inn.bounds();
        film(context, world, "night", orbit(box.getCenter().getX(), box.getCenter().getZ(), box.minY() + 20, box.minY() + 5, 44, 300));
    }

    /** 镇界里还有多少格草皮露在外头（分街巷空地和各屋自带的）、草花多少；巷子里一步上不去的坎有几处。 */
    private void paving(TestSingleplayerContext world, WildSettlement town) {
        String line = world.getServer().computeOnServer(server -> {
            ServerLevel level = server.overworld();
            BlockPos origin = ground(level, town).origin();
            TownTerrace.Ground ground = ground(level, town).ground();
            int open = 0;
            int plants = 0;
            List<String> spots = new ArrayList<>();
            java.util.Map<String, Integer> own = new java.util.TreeMap<>();
            for (int x = 0; x < TownLayout.SIDE; x++) {
                for (int z = 0; z < TownLayout.SIDE; z++) {
                    for (int y = ground.at(x, z) - 1; y <= ground.at(x, z) + 6; y++) {
                        BlockPos at = new BlockPos(origin.getX() + x, y, origin.getZ() + z);
                        var state = level.getBlockState(at);
                        boolean plant = state.getBlock() instanceof net.minecraft.world.level.block.VegetationBlock;
                        if (!plant && (!state.is(net.minecraft.world.level.block.Blocks.GRASS_BLOCK) || level.getBlockState(at.above()).isSolid())) {
                            continue;
                        }
                        WildHouse in = town.houses().stream().filter(house -> house.bounds().isInside(at)).findFirst().orElse(null);
                        if (in == null && plant) {
                            plants++;
                        } else if (in == null) {
                            open++;
                            spots.add(at.toShortString());
                        } else if (!plant) {
                            own.merge(in.id().replaceAll("#.*", ""), 1, Integer::sum);
                        }
                    }
                }
            }
            int cliffs = 0;
            for (TownLayout.Box lane : ground.lanes()) {
                boolean alongX = lane.x1() - lane.x0() >= lane.z1() - lane.z0();
                for (int t = (alongX ? lane.x0() : lane.z0()) + 1; t <= (alongX ? lane.x1() : lane.z1()); t++) {
                    int step = alongX ? ground.at(t, lane.cz()) - ground.at(t - 1, lane.cz()) : ground.at(lane.cx(), t) - ground.at(lane.cx(), t - 1);
                    cliffs += Math.abs(step) > 1 ? 1 : 0;
                }
            }
            return "镇界内露天草方块剩 " + open + " 格 " + spots.subList(0, Math.min(8, spots.size())) + "，草花 " + plants + "；屋自带 " + own
                    + "；巷子一步过 1 格的 " + cliffs + " 处";
        });
        report.append(line).append('\n');
    }

    /** 屋后空地：绕着水井低低地转一圈，看屋和屋之间的地面。 */
    private void yard(ClientGameTestContext context, TestSingleplayerContext world, WildSettlement town) {
        var well = town.houses().stream().filter(house -> house.id().equals("well")).findFirst().orElseThrow().bounds();
        film(context, world, "yard", orbit(well.getCenter().getX() + 0.5, well.getCenter().getZ() + 0.5, well.minY() + 13, well.minY() + 1, 15, 240));
    }

    /** 灯落了几盏；整镇还有多少格夜里会刷怪（方块光为 0、原版认站得住怪），分露天、屋里檐下、屋顶。 */
    private void lamps(TestSingleplayerContext world, WildSettlement town) {
        String line = world.getServer().computeOnServer(server -> {
            ServerLevel level = server.overworld();
            BlockPos origin = ground(level, town).origin();
            TownTerrace.Ground ground = ground(level, town).ground();
            java.util.Map<String, Integer> lamps = new java.util.TreeMap<>();
            pieces(level, town).stream().filter(TownLamp.class::isInstance).map(piece -> ((TownLamp) piece).name())
                    .forEach(name -> lamps.merge(name.replaceAll("#.*", ""), 1, Integer::sum));
            int[] all = new int[3];
            int[] dark = new int[3];
            int street = 0;
            List<List<String>> spots = List.of(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
            java.util.Map<String, Integer> indoors = new java.util.TreeMap<>();
            for (int x = 0; x < TownLayout.SIDE; x++) {
                for (int z = 0; z < TownLayout.SIDE; z++) {
                    int floor = ground.at(x, z) + 1;
                    for (int y = floor; y < floor + 30; y++) {
                        BlockPos at = new BlockPos(origin.getX() + x, y, origin.getZ() + z);
                        if (!SpawnPlacementTypes.ON_GROUND.isSpawnPositionOk(level, at, EntityTypes.ZOMBIE)) {
                            continue;
                        }
                        WildHouse in = town.houses().stream().filter(house -> house.bounds().isInside(at)).findFirst().orElse(null);
                        int kind = in == null ? 0 : level.canSeeSky(at) && y > floor + 2 ? 2 : 1;
                        all[kind]++;
                        if (level.getBrightness(LightLayer.BLOCK, at) > 0) {
                            continue;
                        }
                        dark[kind]++;
                        spots.get(kind).add(at.toShortString());
                        if (in != null && kind == 1) {
                            indoors.merge(in.id().replaceAll("#.*", ""), 1, Integer::sum);
                        }
                        street += in == null && (Math.abs(x - TownLayout.SIDE / 2) <= TownLayout.STREET / 2 || Math.abs(z - TownLayout.SIDE / 2) <= TownLayout.STREET / 2) ? 1 : 0;
                    }
                }
            }
            StringBuilder out = new StringBuilder(lamps + "；会刷怪的格：");
            String[] names = {"露天", "屋占地里（屋里、檐下、院子）", "屋顶"};
            for (int kind = 0; kind < 3; kind++) {
                List<String> found = spots.get(kind);
                int every = Math.max(1, found.size() / 16);
                out.append(names[kind]).append(' ').append(dark[kind]).append(" / ").append(all[kind]).append(' ')
                        .append(java.util.stream.IntStream.range(0, found.size()).filter(i -> i % every == 0).mapToObj(found::get).toList()).append("；");
            }
            // 原版自然刷怪问的就是这张表；镇心街上、屋顶高处、地底各问一处，镇外再问一处作对照。
            List<Integer> tables = new ArrayList<>();
            for (BlockPos at : List.of(town.center().above(), town.center().above(10), town.center().below(40), town.center().offset(TownLayout.SIDE, 1, 0))) {
                tables.add(level.getChunkSource().getGenerator().getMobsAt(level.getBiome(at), level.structureManager(),
                        net.minecraft.world.entity.MobCategory.MONSTER, at).unwrap().size());
            }
            out.append("自然刷的敌对怪种数，镇心街上、屋顶高处、地底、镇外 ").append(tables).append("；脾性 ")
                    .append(dev.kizuna.meridian.town.api.TownTraits.of(level, town)).append('；');
            for (WildHouse house : town.houses()) {
                for (BlockPos at : house.anchors("board")) {
                    out.append("告示板 ").append(at.toShortString()).append(dev.kizuna.meridian.story.api.NoticeBoards.readable(level, at)
                            && dev.kizuna.meridian.story.api.NoticeBoards.readable(level, at.above()) ? " 右键看得到榜文；" : " 右键看不到榜文；");
                }
            }
            return out + "大街上 " + street + "；屋占地里按屋 " + indoors;
        });
        report.append("街灯 ").append(line).append('\n');
    }

    private static List<StructurePiece> pieces(ServerLevel level, WildSettlement town) {
        return level.structureManager().startsForStructure(ChunkPos.containing(town.center()), structure -> structure instanceof TownStructure)
                .stream().flatMap(start -> start.getPieces().stream()).toList();
    }

    private static TownGround ground(ServerLevel level, WildSettlement town) {
        return pieces(level, town).stream().filter(TownGround.class::isInstance).map(TownGround.class::cast).findFirst().orElseThrow();
    }

    /** 最长的一条横巷，从这头走到那头。 */
    private List<Shot> lane(TestSingleplayerContext world, WildSettlement town) {
        double[][] ends = world.getServer().computeOnServer(server -> {
            TownGround ground = ground(server.overworld(), town);
            TownLayout.Box lane = ground.ground().lanes().stream()
                    .max(java.util.Comparator.comparingInt(box -> box.x1() - box.x0())).orElseThrow();
            double z = ground.origin().getZ() + lane.cz() + 0.5;
            return new double[][] {{ground.origin().getX() + lane.x0() + 0.5, z}, {ground.origin().getX() + lane.x1() + 0.5, z}};
        });
        return shots(world, List.of(ends[0], ends[1]));
    }

    /** 真实世界生成里，客栈后院的庄稼落下来还在不在。 */
    private void crops(TestSingleplayerContext world, WildHouse inn) {
        long left = world.getServer().computeOnServer(server -> BlockPos.betweenClosedStream(inn.bounds())
                .filter(at -> server.overworld().getBlockState(at).getBlock() instanceof net.minecraft.world.level.block.CropBlock).count());
        report.append("客栈后院庄稼 ").append(left).append(" 格\n");
    }

    /** 真世界生成里床全不全：每个床位都在，两半接得上（跨区块的也一样）。 */
    private void beds(TestSingleplayerContext world, WildSettlement town) {
        String broken = world.getServer().computeOnServer(server -> {
            ServerLevel level = server.overworld();
            int all = 0;
            int split = 0;
            List<String> bad = new ArrayList<>();
            for (WildHouse house : town.houses()) {
                for (BlockPos at : house.anchors("bed")) {
                    all++;
                    var state = level.getBlockState(at);
                    if (!(state.getBlock() instanceof net.minecraft.world.level.block.BedBlock)) {
                        bad.add(house.id() + " " + at.toShortString());
                        continue;
                    }
                    BlockPos other = at.relative(net.minecraft.world.level.block.BedBlock.getConnectedDirection(state));
                    split += at.getX() >> 4 != other.getX() >> 4 || at.getZ() >> 4 != other.getZ() >> 4 ? 1 : 0;
                    if (!level.getBlockState(other).is(state.getBlock())) {
                        bad.add(house.id() + " 半截 " + at.toShortString());
                    }
                }
            }
            return all + " 张，跨区块 " + split + " 张，缺的 " + bad;
        });
        report.append("床 ").append(broken).append('\n');
    }

    /** 离客栈最近的城门外 20 格走进来，沿大街到客栈正门外，再进大堂。 */
    private List<Shot> street(TestSingleplayerContext world, WildSettlement town, WildHouse inn) {
        int doorX = inn.entrance().getX();
        BlockPos gate = town.gates().stream().filter(at -> at.getZ() == town.center().getZ())
                .min(java.util.Comparator.comparingInt(at -> Math.abs(at.getX() - doorX))).orElseThrow();
        double out = Math.signum(gate.getX() - town.center().getX());
        List<double[]> corners = new ArrayList<>();
        corners.add(new double[] {gate.getX() + out * 20 + 0.5, gate.getZ() + 0.5});
        corners.add(new double[] {doorX + 0.5, gate.getZ() + 0.5});
        corners.add(new double[] {doorX + 0.5, inn.entrance().getZ() + 0.5});
        List<Shot> shots = shots(world, corners);
        world.getServer().runOnServer(server -> doors(server.overworld(), inn));
        return shots;
    }

    /** 贴着地面沿折线走，眼朝前。 */
    private List<Shot> shots(TestSingleplayerContext world, List<double[]> corners) {
        List<double[]> path = new ArrayList<>();
        for (int i = 0; i + 1 < corners.size(); i++) {
            double[] a = corners.get(i);
            double[] b = corners.get(i + 1);
            int count = (int) Math.ceil(Math.hypot(b[0] - a[0], b[1] - a[1]) / STEP);
            for (int k = 0; k < count; k++) {
                path.add(new double[] {a[0] + (b[0] - a[0]) * k / count, a[1] + (b[1] - a[1]) * k / count});
            }
        }
        double[] feet = world.getServer().computeOnServer(server -> {
            ServerLevel level = server.overworld();
            double[] ys = new double[path.size()];
            double y = ground(level, (int) Math.floor(path.getFirst()[0]), (int) Math.floor(path.getFirst()[1]));
            for (int i = 0; i < ys.length; i++) {
                y = floor(level, path.get(i)[0], y, path.get(i)[1]);
                ys[i] = y;
            }
            return ys;
        });
        List<Shot> shots = new ArrayList<>();
        for (int i = 0; i < path.size(); i++) {
            int ahead = Math.min(path.size() - 1, i + LOOK);
            double[] at = path.get(i);
            double[] to = path.get(ahead);
            if (ahead - i < 4) {
                break;
            }
            double y = 0;
            int from = Math.max(0, i - 5);
            int until = Math.min(feet.length - 1, i + 5);
            for (int k = from; k <= until; k++) {
                y += feet[k] / (until - from + 1);
            }
            shots.add(new Shot(at[0], y, at[1], to[0], y + EYE, to[1]));
        }
        return shots;
    }

    /** 从 y 起往上最多一格、往下最多三格找落脚的高。 */
    private static double floor(ServerLevel level, double x, double y, double z) {
        for (int k = 1; k >= -3; k--) {
            BlockPos at = BlockPos.containing(x, Math.floor(y + 0.01) + k, z);
            var below = level.getBlockState(at.below()).getCollisionShape(level, at.below());
            if (!below.isEmpty() && (level.getBlockState(at).getCollisionShape(level, at).isEmpty() || level.getBlockState(at).getBlock() instanceof DoorBlock)) {
                return at.getY() - 1 + below.max(net.minecraft.core.Direction.Axis.Y);
            }
        }
        return y;
    }

    /** 把这座屋的门都推开（拍走进去用）。 */
    private static void doors(ServerLevel level, WildHouse house) {
        var box = house.bounds();
        for (BlockPos at : BlockPos.betweenClosed(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ())) {
            open(level, at);
        }
    }

    private static void open(ServerLevel level, BlockPos at) {
        BlockState state = level.getBlockState(at);
        if (state.getBlock() instanceof DoorBlock door && !door.isOpen(state)) {
            door.setOpen(null, level, state, at.immutable(), true);
        }
    }

    /** 真人那样用：生存模式走到告示板前，对着它按右键，翻书的界面得打开。连走近到翻开录一段。 */
    private void board(ClientGameTestContext context, TestSingleplayerContext world, WildSettlement town) {
        WildHouse house = town.houses().stream().filter(one -> !one.anchors("board").isEmpty()).findFirst().orElseThrow();
        BlockPos at = house.anchors("board").getFirst();
        world.getServer().runCommand("gamemode survival @a");
        context.waitTicks(40);
        // 新玩家头一回进生存会弹开局的界面，先关掉。
        context.runOnClient(client -> client.gui.setScreen(null));
        Path out = folder("board");
        int frame = 0;
        double[] stand = {at.getX() + 0.5 + house.facing().getStepX() * 5.0, at.getZ() + 0.5 + house.facing().getStepZ() * 5.0};
        double y = world.getServer().computeOnServer(server -> ground(server.overworld(), (int) Math.floor(stand[0]), (int) Math.floor(stand[1])));
        world.getServer().runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f facing %.2f %.2f %.2f", stand[0], y, stand[1],
                at.getX() + 0.5, at.getY() + 1.0, at.getZ() + 0.5));
        context.waitTicks(20);
        render(world);
        context.getInput().holdKey(options -> options.keyUp);
        for (int i = 0; i < 40; i++) {
            boolean near = context.computeOnClient(client -> client.player.distanceToSqr(at.getX() + 0.5, client.player.getY(), at.getZ() + 0.5) < 6);
            if (near) {
                context.getInput().releaseKey(options -> options.keyUp);
            }
            frame = snap(context, out, frame);
        }
        context.getInput().releaseKey(options -> options.keyUp);
        context.getInput().lookAt(at.above());
        for (int i = 0; i < 20; i++) {
            frame = snap(context, out, frame);
        }
        String aimed = context.computeOnClient(client -> client.hitResult instanceof net.minecraft.world.phys.BlockHitResult hit
                ? client.level.getBlockState(hit.getBlockPos()) + " " + hit.getBlockPos().toShortString() : String.valueOf(client.hitResult));
        context.getInput().pressKey(options -> options.keyUse);
        boolean opened = false;
        for (int i = 0; i < 80; i++) {
            frame = snap(context, out, frame);
            opened |= context.computeOnClient(client -> client.gui.screen() instanceof net.minecraft.client.gui.screens.inventory.BookViewScreen);
        }
        String text = context.computeOnClient(client -> client.gui.screen() == null ? "没有界面"
                : client.gui.screen().getClass().getSimpleName() + "：" + client.gui.screen().getNarrationMessage().getString().replace('\n', ' '));
        cut(out);
        report.append("告示板右键：准星 ").append(aimed).append("；").append(opened ? "打开了 " : "没打开 ").append(text).append("；").append(frame).append(" 帧\n");
        write();
        context.runOnClient(client -> client.gui.setScreen(null));
        world.getServer().runCommand("gamemode spectator @a");
        context.waitTicks(5);
        if (!opened) {
            throw new AssertionError("右键告示板没翻开榜文：" + report);
        }
    }

    /** 一段拍完交给外头的脚本压成片子（{@code -Dmeridian.town.cut=脚本}），后台跑，不等它；没给就只留帧。 */
    private static void cut(Path out) {
        String script = System.getProperty("meridian.town.cut", "");
        if (script.isEmpty()) {
            return;
        }
        try {
            new ProcessBuilder("setsid", script, out.toAbsolutePath().toString()).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    private static int snap(ClientGameTestContext context, Path out, int frame) {
        Path file = out.resolve(String.format(Locale.ROOT, "frame-%05d.png", frame));
        context.runOnClient(client -> ClientFrames.capture(client, file, WIDTH, HEIGHT));
        context.waitTick();
        return frame + 1;
    }

    /** 刷怪实测守多少刻。 */
    private static final int WILD_TICKS = 3600;

    /**
     * 夜里开着自然刷怪守在镇心三分钟，数新冒出来的敌对怪头一眼在镇里还是镇外：镇里不该有原版的，镇外得有（不然这一测不算数）。
     */
    private void wild(ClientGameTestContext context, TestSingleplayerContext world, WildSettlement town) {
        var host = world.getServer();
        for (String command : List.of("difficulty hard", "time set 18000", "gamemode creative @a", "gamerule spawn_mobs true", "gamerule spawn_monsters true")) {
            host.runCommand(command);
        }
        BlockPos center = town.center();
        host.runCommand("tp @a " + center.getX() + " " + (center.getY() + 1) + " " + center.getZ());
        context.waitTicks(20);
        java.util.Set<java.util.UUID> seen = new java.util.HashSet<>();
        java.util.Map<String, Integer> in = new java.util.TreeMap<>();
        java.util.Map<String, Integer> out = new java.util.TreeMap<>();
        List<String> spots = new ArrayList<>();
        for (int tick = 0; tick < WILD_TICKS; tick++) {
            boolean first = tick == 0;
            host.runOnServer(server -> {
                for (var entity : server.overworld().getAllEntities()) {
                    if (!(entity instanceof net.minecraft.world.entity.monster.Enemy) || !seen.add(entity.getUUID()) || first) {
                        continue;
                    }
                    String kind = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
                    boolean inside = Math.abs(entity.getX() - center.getX()) <= TownLayout.SIDE / 2.0
                            && Math.abs(entity.getZ() - center.getZ()) <= TownLayout.SIDE / 2.0;
                    (inside ? in : out).merge(kind, 1, Integer::sum);
                    if (inside) {
                        spots.add(kind + "@" + entity.blockPosition().toShortString());
                    }
                }
            });
            context.waitTick();
        }
        report.append("夜里守 ").append(WILD_TICKS).append(" 刻，新冒出来的敌对怪：镇里 ").append(in).append(' ')
                .append(spots.subList(0, Math.min(12, spots.size()))).append("；镇外 ").append(out).append('\n');
        write();
        host.runCommand("gamerule spawn_monsters false");
        host.runCommand("gamemode spectator @a");
        // 幻翼不查结构的刷怪表，只看玩家多久没睡。
        if (out.isEmpty() || in.keySet().stream().anyMatch(kind -> kind.startsWith("minecraft:") && !kind.equals("minecraft:phantom"))) {
            throw new AssertionError("镇里刷了怪，或者镇外没刷（测不出来）：" + report);
        }
    }

    /** 一个村民从街上自己走进客栈、上楼、到床边；镜头跟在后头。走不到就算没过。 */
    private void npc(ClientGameTestContext context, TestSingleplayerContext world, WildHouse inn) {
        BlockPos bed = inn.anchors("bed").getFirst();
        BlockPos start = inn.entrance().relative(inn.facing(), inn.bounds().getZSpan() / 2 + 6);
        Villager[] walker = new Villager[1];
        world.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            BlockPos at = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    new BlockPos(start.getX(), 0, inn.facing().getStepZ() < 0 ? inn.bounds().minZ() - 6 : inn.bounds().maxZ() + 6));
            Villager villager = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
            villager.snapTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0, 0);
            villager.getAttribute(Attributes.FOLLOW_RANGE).setBaseValue(96);
            villager.getNavigation().setCanOpenDoors(true);
            villager.getNavigation().setMaxVisitedNodesMultiplier(20);
            villager.getNavigation().updatePathfinderMaxVisitedNodes();
            // 村民自己的日程会抢着改路线，关掉，只看路走不走得通。
            villager.getBrain().removeAllBehaviors();
            level.addFreshEntity(villager);
            walker[0] = villager;
        });
        Path out = folder("npc");
        double[] camera = null;
        int frame = 0;
        boolean arrived = false;
        double yaw = 0;
        for (int tick = 0; tick < NPC_TIMEOUT && !arrived; tick++) {
            double[] at = world.getServer().computeOnServer(server -> {
                Villager villager = walker[0];
                ServerLevel level = server.overworld();
                if (villager.getNavigation().isDone()) {
                    villager.getNavigation().moveTo(villager.getNavigation().createPath(bed, 1), 0.6);
                }
                for (BlockPos near : BlockPos.betweenClosed(villager.blockPosition().offset(-1, 0, -1), villager.blockPosition().offset(1, 0, 1))) {
                    open(level, near);
                }
                boolean there = villager.blockPosition().distManhattan(bed) <= 2;
                return new double[] {villager.getX(), villager.getY(), villager.getZ(), there ? 1 : 0};
            });
            arrived = at[3] > 0;
            if (camera == null) {
                camera = new double[] {at[0], at[1] + 0.5, at[2] - inn.facing().getOpposite().getStepZ() * 3.0};
                double[] first = camera;
                context.runOnClient(client -> client.player.snapTo(first[0], first[1], first[2], 0, 0));
                context.waitTicks(20);
                render(world);
            }
            // 镜头跟在后面 2.6 格，走它走过的地方。
            double dx = at[0] - camera[0];
            double dz = at[2] - camera[2];
            double away = Math.hypot(dx, dz);
            if (away > 2.6) {
                camera[0] += dx * (away - 2.6) / away;
                camera[2] += dz * (away - 2.6) / away;
            }
            camera[1] += (at[1] + 0.35 - camera[1]) * 0.12;
            double want = Math.toDegrees(Math.atan2(-dx, dz));
            yaw = frame == 0 ? want : yaw + Mth.wrapDegrees(want - yaw) * 0.2;
            double[] eye = camera.clone();
            float shown = (float) yaw;
            Path file = out.resolve(String.format(Locale.ROOT, "frame-%05d.png", frame++));
            context.runOnClient(client -> {
                client.player.setDeltaMovement(0, 0, 0);
                client.player.snapTo(eye[0], eye[1], eye[2], shown, 12);
                client.player.setYHeadRot(shown);
                ClientFrames.capture(client, file, WIDTH, HEIGHT);
            });
            context.waitTick();
        }
        String route = world.getServer().computeOnServer(server -> {
            var path = walker[0].getNavigation().getPath();
            return walker[0].position() + (path == null ? " 没路" : " 路 " + path.getNextNodeIndex() + "/" + path.getNodeCount()
                    + " 末 " + path.getEndNode() + " 到得了 " + path.canReach());
        });
        report.append(route).append('\n');
        BlockPos end = world.getServer().computeOnServer(server -> walker[0].blockPosition());
        report.append("npc ").append(frame).append(" 帧，从街上到床 ").append(bed.toShortString()).append(arrived ? "：走到了" : "：没走到，停在 " + end.toShortString()).append('\n');
        world.getServer().runOnServer(server -> walker[0].discard());
        write();
        if (!arrived) {
            throw new AssertionError("村民走不到客栈楼上：" + report);
        }
    }
}
