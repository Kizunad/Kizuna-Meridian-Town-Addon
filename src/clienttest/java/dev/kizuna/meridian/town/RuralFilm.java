package dev.kizuna.meridian.town;

import dev.kizuna.meridian.town.world.RuralStructure;
import dev.kizuna.meridian.wildhouses.api.WildHouse;
import dev.kizuna.meridian.wildhouses.api.WildSettlement;
import dev.kizuna.meridian.wildhouses.api.WildSettlements;
import dev.kizuna.meridian.wildhouses.api.WildWorldgen;
import dev.kizuna.meridian.wildhouses.world.PathPiece;
import dev.kizuna.meridian.wildhouses.world.SettlementGroundwork;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

/**
 * 真实地形里的庄子：先推算出生点四周有哪些候选点落得下（写进报告：成几座、推算一座多久、临水的几座），
 * 再挑几座合起来房型最全的过去，每座绕一圈、逐屋一张，夜里再绕一圈。{@code -Ptown.hamlets=几座}，默认 3。
 */
final class RuralFilm {
    private static final int WIDTH = 960;
    private static final int HEIGHT = 540;
    private static final double EYE = 1.62;
    private static final int HAMLETS = Integer.getInteger("meridian.town.hamlets", 3);
    /** 往外推算几圈候选格。 */
    private static final int RINGS = 5;
    private static final int TIMEOUT = 20 * 60 * 10;
    private static final int RENDER_TIMEOUT = 400;
    private static final int STEADY = 5;

    private record Found(ChunkPos chunk, BlockPos center, Set<String> templates, boolean wet) { }

    private final TownClientTest film;
    private final ClientGameTestContext context;
    private final TestSingleplayerContext world;
    private final long seed;
    /** 已经进屋看过的样子。 */
    private final Set<String> inside = new HashSet<>();

    RuralFilm(TownClientTest film, ClientGameTestContext context, TestSingleplayerContext world, long seed) {
        this.film = film;
        this.context = context;
        this.world = world;
        this.seed = seed;
    }

    void run() {
        List<Found> found = survey();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < HAMLETS && !found.isEmpty(); i++) {
            Found best = found.getFirst();
            for (Found one : found) {
                if (fresh(one, seen) > fresh(best, seen)) {
                    best = one;
                }
            }
            found.remove(best);
            seen.addAll(best.templates());
            shoot(best, "hamlet-" + (i + 1));
        }
        film.report.append("拍到的房型 ").append(seen.size()).append(" 种：").append(new java.util.TreeSet<>(seen)).append('\n');
        if (seen.isEmpty()) {
            throw new AssertionError("四周一座庄子都落不下");
        }
    }

    private static long fresh(Found one, Set<String> seen) {
        return one.templates().stream().filter(template -> !seen.contains(template)).count();
    }

    /** 在后台线程上按世界生成的同一套判定推算。 */
    private List<Found> survey() {
        CompletableFuture<List<Found>> work = world.getServer().computeOnServer(server -> {
            ServerLevel level = server.overworld();
            return CompletableFuture.supplyAsync(() -> survey(level));
        });
        for (int i = 0; i < TIMEOUT && !work.isDone(); i += 20) {
            context.waitTicks(20);
        }
        return new ArrayList<>(work.join());
    }

    private List<Found> survey(ServerLevel level) {
        var access = level.registryAccess();
        var set = access.lookupOrThrow(Registries.STRUCTURE_SET).getOrThrow(RuralStructure.SET).value();
        RuralStructure rural = (RuralStructure) set.structures().getFirst().structure().value();
        RandomSpreadStructurePlacement spread = (RandomSpreadStructurePlacement) set.placement();
        var source = level.getChunkSource();
        List<Found> found = new ArrayList<>();
        int asked = 0;
        long worst = 0;
        long total = 0;
        for (int x = -RINGS; x <= RINGS; x++) {
            for (int z = -RINGS; z <= RINGS; z++) {
                ChunkPos chunk = spread.getPotentialStructureChunk(seed, x * spread.spacing(), z * spread.spacing());
                asked++;
                long began = System.nanoTime();
                var stub = rural.findValidGenerationPoint(new Structure.GenerationContext(access, source.getGenerator(), source.getGenerator().getBiomeSource(),
                        source.randomState(), level.getStructureManager(), seed, chunk, level, rural.biomes()::contains));
                long took = System.nanoTime() - began;
                worst = Math.max(worst, took);
                total += took;
                if (stub.isEmpty()) {
                    continue;
                }
                List<StructurePiece> pieces = stub.get().getPiecesBuilder().build().pieces();
                Set<String> templates = new HashSet<>();
                boolean wet = false;
                for (StructurePiece piece : pieces) {
                    var model = WildWorldgen.houseOf(piece).flatMap(rural::modelOf);
                    model.ifPresent(one -> templates.add(one.template().getPath()));
                    wet |= model.isPresent() && model.get().water().isPresent();
                }
                BoundingBox box = StructurePiece.createBoundingBox(pieces.stream());
                if (box.minX() >> 4 < chunk.x() - 8 || box.maxX() >> 4 > chunk.x() + 8 || box.minZ() >> 4 < chunk.z() - 8 || box.maxZ() >> 4 > chunk.z() + 8) {
                    throw new AssertionError("庄子超出起点 ±8 区块：" + chunk + " " + box);
                }
                found.add(new Found(chunk, stub.get().position(), templates, wet));
            }
        }
        film.report.append(String.format(Locale.ROOT, "候选 %d 处，落得下 %d 座，临水 %d 座；推算平均 %.1f 毫秒，最慢 %.1f 毫秒%n", asked, found.size(),
                found.stream().filter(Found::wet).count(), total / 1e6 / asked, worst / 1e6));
        found.forEach(one -> film.report.append("  ").append(one.center().toShortString()).append(one.wet() ? " 临水 " : " ").append(one.templates().size()).append(" 种\n"));
        return found;
    }

    private void shoot(Found one, String name) {
        var host = world.getServer();
        BlockPos center = one.center();
        host.runCommand("time set 4000");
        host.runCommand("tp @a " + center.getX() + " " + (center.getY() + 40) + " " + center.getZ());
        Optional<WildSettlement> placed = Optional.empty();
        for (int i = 0; i < TIMEOUT && placed.isEmpty(); i += 20) {
            context.waitTicks(20);
            placed = host.computeOnServer(server -> WildSettlements.nearest(server.overworld(), center, RuralStructure.KIND)
                    .filter(settlement -> settlement.center().distManhattan(center) < 64));
        }
        WildSettlement hamlet = placed.orElseThrow(() -> new AssertionError("庄子没登记 " + center));
        boolean done = false;
        for (int i = 0; i < TIMEOUT && !done; i += 20) {
            context.waitTicks(20);
            done = host.computeOnServer(server -> SettlementGroundwork.done(server.overworld(), hamlet.id()));
        }
        film.report.append(name).append(' ').append(center.toShortString()).append(done ? " 整地做完" : " 整地没做完").append('\n');
        for (WildHouse house : hamlet.houses()) {
            film.report.append("  ").append(house.id()).append(' ').append(house.bounds()).append(" 朝 ").append(house.facing()).append('\n');
        }
        String path = world.getServer().computeOnServer(server -> path(server.overworld(), hamlet));
        film.report.append(path);
        film.write();
        int y = hamlet.center().getY();
        film.film(context, world, name + "-aerial", TownClientTest.orbit(hamlet.center().getX(), hamlet.center().getZ(), y + 48, y, 78, 240));
        Path out = film.folder(name + "-houses");
        for (WildHouse house : hamlet.houses()) {
            stills(out, hamlet, house);
            String kind = house.id().split("#")[0];
            if (inside.add(kind + house.bounds().getYSpan() + "-" + (house.bounds().getXSpan() * house.bounds().getZSpan()))) {
                house.anchor("work").ifPresent(at -> film.film(context, world, name + "-in-" + house.id().replace('#', '_'), TownClientTest.pan(at, 48)));
            }
        }
        film.film(context, world, name + "-walk", walk(hamlet));
        host.runCommand("time set 18000");
        context.waitTicks(20);
        film.film(context, world, name + "-night", TownClientTest.orbit(hamlet.center().getX(), hamlet.center().getZ(), y + 26, y + 2, 52, 160));
        sleepers(hamlet, name);
    }

    /** 每家门口放一个村民，天黑了看他们自己走回屋、上床：先跟着头一家拍进门，再逐屋拍睡下的，最后撤走。 */
    private void sleepers(WildSettlement hamlet, String name) {
        List<WildHouse> homes = hamlet.houses().stream().filter(house -> house.anchor("bed").isPresent()).toList();
        if (homes.isEmpty()) {
            return;
        }
        var host = world.getServer();
        host.runCommand("time set 9000");
        List<UUID> people = host.computeOnServer(server -> {
            ServerLevel level = server.overworld();
            List<UUID> spawned = new ArrayList<>();
            for (WildHouse house : homes) {
                BlockPos at = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, step(house));
                Villager villager = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
                villager.snapTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5);
                level.addFreshEntity(villager);
                spawned.add(villager.getUUID());
            }
            return spawned;
        });
        // 先让他们认下床，再入夜。
        context.waitTicks(200);
        host.runCommand("time set 12600");
        BlockPos door = homes.getFirst().entrance();
        Vec3 out = Vec3.atCenterOf(door).add(homes.getFirst().facing().getStepX() * 9, 3, homes.getFirst().facing().getStepZ() * 9);
        List<TownClientTest.Shot> watch = java.util.Collections.nCopies(200, new TownClientTest.Shot(out.x, out.y, out.z, door.getX() + 0.5, door.getY() + 1, door.getZ() + 0.5));
        film.film(context, world, name + "-homeward", watch);
        context.waitTicks(1200);
        String line = host.computeOnServer(server -> {
            ServerLevel level = server.overworld();
            StringBuilder text = new StringBuilder();
            int asleep = 0;
            for (int i = 0; i < people.size(); i++) {
                if (level.getEntity(people.get(i)) instanceof Villager villager && villager.isSleeping()) {
                    asleep++;
                } else {
                    var left = level.getEntity(people.get(i));
                    text.append("    没睡下：").append(homes.get(i).id()).append(" 门口那个，在 ").append(left == null ? "不见了" : left.blockPosition().toShortString()).append('\n');
                }
            }
            return "  夜里睡下 " + asleep + "/" + people.size() + '\n' + text;
        });
        film.report.append(line);
        film.write();
        for (WildHouse house : homes.subList(0, Math.min(4, homes.size()))) {
            film.film(context, world, name + "-asleep-" + house.id().replace('#', '_'), TownClientTest.pan(house.anchor("bed").orElseThrow(), 48));
        }
        host.runOnServer(server -> people.forEach(id -> {
            if (server.overworld().getEntity(id) instanceof Villager villager) {
                villager.discard();
            }
        }));
    }

    /** 真铺出来的土路：量每一步的高低差，一步过一格的走不顺。 */
    private static String path(ServerLevel level, WildSettlement hamlet) {
        int steps = 0;
        int steep = 0;
        String first = "";
        for (List<BlockPos> route : routes(level, hamlet)) {
            for (int i = 1; i < route.size(); i++) {
                steps++;
                if (Math.abs(route.get(i).getY() - route.get(i - 1).getY()) > 1 && steep++ == 0) {
                    first = route.get(i).toShortString();
                }
            }
        }
        return "  土路 " + steps + " 步，一步过一格的 " + steep + " 处" + (steep > 0 ? "，头一处 " + first : "") + '\n';
    }

    /** 从路亭（没有就从头一家）门口顺着土路走到打谷场，和从每家走到打谷场。 */
    private static List<List<BlockPos>> routes(ServerLevel level, WildSettlement hamlet) {
        Set<Long> cells = new HashSet<>();
        for (StructurePiece piece : pieces(level, hamlet)) {
            if (piece instanceof PathPiece path) {
                for (int i = 0; i < path.cellCount(); i++) {
                    cells.add(BlockPos.asLong(path.cellX(i), 0, path.cellZ(i)));
                }
            }
        }
        WildHouse square = hamlet.houses().getFirst();
        BlockPos goal = step(square);
        List<List<BlockPos>> routes = new ArrayList<>();
        for (WildHouse house : hamlet.houses()) {
            if (house == square || house.id().startsWith("field") && !house.id().startsWith("field_hut")) {
                continue;
            }
            List<BlockPos> route = route(cells, step(house), goal);
            route.replaceAll(at -> level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, at));
            routes.add(route);
        }
        return routes;
    }

    private static List<StructurePiece> pieces(ServerLevel level, WildSettlement hamlet) {
        var structure = level.registryAccess().lookupOrThrow(Registries.STRUCTURE).getValue(RuralStructure.KIND);
        ChunkPos middle = ChunkPos.containing(hamlet.center());
        for (int x = middle.x() - 3; x <= middle.x() + 3; x++) {
            for (int z = middle.z() - 3; z <= middle.z() + 3; z++) {
                var start = level.getChunk(x, z).getStartForStructure(structure);
                if (start != null && start.isValid()) {
                    return start.getPieces();
                }
            }
        }
        throw new AssertionError("找不到庄子的起点 " + hamlet.center());
    }

    /** 门口往外第一格。 */
    private static BlockPos step(WildHouse house) {
        BlockPos at = house.entrance();
        while (house.bounds().minX() <= at.getX() && at.getX() <= house.bounds().maxX() && house.bounds().minZ() <= at.getZ() && at.getZ() <= house.bounds().maxZ()) {
            at = at.relative(house.facing());
        }
        return at.atY(0);
    }

    private static List<BlockPos> route(Set<Long> cells, BlockPos from, BlockPos to) {
        java.util.Map<Long, Long> back = new java.util.HashMap<>();
        java.util.ArrayDeque<BlockPos> open = new java.util.ArrayDeque<>(List.of(to));
        back.put(to.asLong(), to.asLong());
        while (!open.isEmpty() && !back.containsKey(from.asLong())) {
            BlockPos at = open.poll();
            for (var way : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                BlockPos next = at.relative(way);
                if (cells.contains(next.asLong()) && !back.containsKey(next.asLong())) {
                    back.put(next.asLong(), at.asLong());
                    open.add(next);
                }
            }
        }
        List<BlockPos> route = new ArrayList<>();
        if (back.containsKey(from.asLong())) {
            for (long at = from.asLong(); ; at = back.get(at)) {
                route.add(BlockPos.of(at));
                if (at == to.asLong()) {
                    break;
                }
            }
        }
        return route;
    }

    /** 从路亭走进庄子：人眼高，看着前头十来步。 */
    private List<TownClientTest.Shot> walk(WildSettlement hamlet) {
        List<BlockPos> route = world.getServer().computeOnServer(server -> routes(server.overworld(), hamlet)).stream()
                .max(java.util.Comparator.comparingInt(List::size)).orElseThrow();
        List<TownClientTest.Shot> shots = new ArrayList<>();
        double y = route.getFirst().getY();
        for (int i = 0; i < (route.size() - 1) * 4; i++) {
            Vec3 at = along(route, i / 4.0);
            Vec3 ahead = along(route, i / 4.0 + 10);
            y += (at.y - y) * 0.2;
            shots.add(new TownClientTest.Shot(at.x, y, at.z, ahead.x, ahead.y + EYE, ahead.z));
        }
        return shots;
    }

    private static Vec3 along(List<BlockPos> route, double far) {
        int i = Math.min((int) far, route.size() - 1);
        BlockPos here = route.get(i);
        BlockPos next = route.get(Math.min(i + 1, route.size() - 1));
        double part = Math.min(far, route.size() - 1) - i;
        return new Vec3(Mth.lerp(part, here.getX(), next.getX()) + 0.5, Mth.lerp(part, here.getY(), next.getY()), Mth.lerp(part, here.getZ(), next.getZ()) + 0.5);
    }

    /** 一屋一张：正面斜上方；临水的再从水那边看一张。镜头到屋子之间有东西挡着就换个角度。 */
    private void stills(Path out, WildSettlement hamlet, WildHouse house) {
        BoundingBox box = house.bounds();
        Vec3 middle = new Vec3((box.minX() + box.maxX() + 1) / 2.0, box.minY() + 3, (box.minZ() + box.maxZ() + 1) / 2.0);
        double front = Math.atan2(house.facing().getStepZ(), house.facing().getStepX());
        double far = Math.max(box.getXSpan(), box.getZSpan()) * 0.8 + 9;
        still(out.resolve(house.id().replace('#', '_') + ".png"), clearest(middle, front, far, 0.55), middle);
        if (house.id().startsWith("water_home") || house.id().startsWith("boat_shed") || house.id().startsWith("landing")) {
            still(out.resolve(house.id().replace('#', '_') + "-water.png"), clearest(middle, front + Math.PI, far, 0.22), middle);
        }
    }

    private Vec3 clearest(Vec3 middle, double angle, double far, double rise) {
        return world.getServer().computeOnServer(server -> {
            ServerLevel level = server.overworld();
            Vec3 best = null;
            double most = -1;
            for (int turn : new int[] {1, -1, 2, -2, 0, 3, -3}) {
                double at = angle + turn * Math.PI / 9;
                Vec3 eye = middle.add(Math.cos(at) * far, far * rise, Math.sin(at) * far);
                var hit = level.clip(new ClipContext(eye, middle, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, CollisionContext.empty()));
                double seen = hit.getType() == HitResult.Type.MISS ? far : hit.getLocation().distanceTo(eye);
                if (seen > most + 2) {
                    most = seen;
                    best = eye;
                }
            }
            return best;
        });
    }

    private void still(Path file, Vec3 eye, Vec3 at) {
        double dx = at.x - eye.x;
        double dz = at.z - eye.z;
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) Math.toDegrees(-Math.atan2(at.y - eye.y, Math.hypot(dx, dz)));
        context.runOnClient(client -> client.player.snapTo(eye.x, eye.y - EYE, eye.z, yaw, pitch));
        context.waitTicks(5);
        int steady = 0;
        for (int i = 0; i < RENDER_TIMEOUT && steady < STEADY; i++) {
            steady = context.computeOnClient(client -> client.levelRenderer.hasRenderedAllSections()) ? steady + 1 : 0;
            context.waitTick();
        }
        context.runOnClient(client -> {
            client.player.setDeltaMovement(0, 0, 0);
            client.player.snapTo(eye.x, eye.y - EYE, eye.z, yaw, pitch);
            client.player.setYHeadRot(yaw);
            ClientFrames.capture(client, file, WIDTH, HEIGHT);
        });
    }
}
