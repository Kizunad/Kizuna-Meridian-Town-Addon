package dev.kizuna.meridian.town.layout;

import dev.kizuna.meridian.wildhouses.layout.HamletLayout;
import dev.kizuna.meridian.wildhouses.layout.HamletLayout.Cell;
import dev.kizuna.meridian.wildhouses.layout.HamletLayout.Placement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * 庄子布局：纯计算，不碰世界。打谷场在正中，住家和牲口棚散在四周、门朝着它；挨着水就有埠头、船棚和临水人家；
 * 田开在外圈，田头搭棚；义庄离人远远的；路亭立在出庄的路上。每间屋各自垫在自己那块地上，不分台面。
 */
public final class RuralLayout {
    private RuralLayout() { }

    /** 一间屋的一个样子。临水的正面踩岸、背面在水里，摆不摆得下由 {@link Banks} 量。 */
    public record House(HamletLayout.Candidate shape, int weight, boolean wet) { }

    /** 一类屋：一座庄子最少、最多几间。 */
    public record Kind(String id, TownLayout.Place place, int min, int max, List<House> houses) {
        public Kind {
            houses = List.copyOf(houses);
        }
    }

    /**
     * @param radius    屋子中心离庄心最远多少格
     * @param gap       屋与屋之间至少空几格
     * @param maxSlope  一间屋占地里的高差上限
     * @param attempts  每间屋试放几次
     * @param minHouses 住人的屋不足这么多间就不成庄子
     * @param minFields 最少几块田（地不平就更少）
     * @param maxFields 最多几块田
     */
    public record Settings(int radius, int gap, int maxSlope, int attempts, int minHouses, int minFields, int maxFields) { }

    /** 临水的一间摆在这块占地上，模板底层落在多高；不是合用的岸时为空。 */
    public interface Banks {
        OptionalInt level(House house, Placement footprint);
    }

    /** 一间屋：名字（同类第一间就叫类名，后面的带 #2、#3）、哪个样子、落在哪。 */
    public record Lot(String name, Kind kind, House house, Placement at) { }

    /** 一块田：四角连田埂，地面高，长边顺着 x 还是 z，种第几种庄稼。 */
    public record Field(int minX, int minZ, int maxX, int maxZ, int y, boolean alongX, int crop) {
        boolean near(int x0, int z0, int x1, int z1, int gap) {
            return minX - gap <= x1 && maxX + gap >= x0 && minZ - gap <= z1 && maxZ + gap >= z0;
        }
    }

    public record Plan(int centerX, int centerZ, List<Lot> lots, List<Cell> path, List<Field> fields) { }

    /** 量地形隔几格取一次；生成器那头也是按四格取样的。 */
    private static final int STEP = 4;
    /** 路网往屋子最远那圈外头再找多远。 */
    private static final int SPARE = 26;
    /** 门前先直着走几格再拐。 */
    static final int FRONT = 3;
    /** 出庄的路过了路亭再往外走多远，越走越淡。 */
    static final int TRAIL = 14;
    /** 田头、庄外、路边的屋离庄心至少是半径的几成。 */
    private static final double FIELD_FROM = 0.5;
    private static final double EDGE_FROM = 0.72;
    /** 义庄离别的屋至少几格。 */
    private static final int LONELY = 14;
    /** 水神庙这类靠水的，占地外几格以内要见得着水。 */
    private static final int BY_WATER = 14;
    /** 田的宽：当中一条水沟，两边各四格浇得到，外头一圈田埂。 */
    static final int FIELD_WIDTH = 11;
    static final int FIELD_SHORT = 11;
    static final int FIELD_LONG = 19;
    private static final int CROPS = 4;
    /** 庄心最多往水边挪多远。 */
    static final int PULL = 28;
    /** 挪过以后庄心离岸大约多远：打谷场和一排屋摆得开。 */
    private static final int OFF_BANK = 34;

    /** 附近有水的，把庄心朝水那边挪一挪，临水的屋才够得着岸；没有水、本来就近的不挪。 */
    public static Cell seat(HamletLayout.Terrain terrain, int centerX, int centerZ) {
        Cell nearest = null;
        double best = Double.MAX_VALUE;
        for (int x = -OFF_BANK - PULL; x <= OFF_BANK + PULL; x += STEP) {
            for (int z = -OFF_BANK - PULL; z <= OFF_BANK + PULL; z += STEP) {
                double far = Math.hypot(x, z);
                if (far < best && terrain.water(centerX + x, centerZ + z)) {
                    best = far;
                    nearest = new Cell(x, z);
                }
            }
        }
        if (nearest == null || best == 0) {
            return new Cell(centerX, centerZ);
        }
        double move = Math.clamp(best - OFF_BANK, -PULL, PULL) / best;
        return new Cell(centerX + (int) Math.round(nearest.x() * move), centerZ + (int) Math.round(nearest.z() * move));
    }

    public static Optional<Plan> plan(List<Kind> kinds, Settings settings, HamletLayout.Terrain terrain, Banks banks,
                                      HamletLayout.Dice dice, int centerX, int centerZ) {
        return new Work(kinds, settings, terrain, banks, dice, centerX, centerZ).run();
    }

    private static final class Work {
        private final List<Kind> kinds;
        private final Settings settings;
        private final HamletLayout.Terrain terrain;
        private final Banks banks;
        private final HamletLayout.Dice dice;
        private final int centerX;
        private final int centerZ;
        private final List<Lot> lots = new ArrayList<>();
        /** 四周一片水也没有：靠水的都不用试。 */
        private boolean dry = true;

        Work(List<Kind> kinds, Settings settings, HamletLayout.Terrain terrain, Banks banks, HamletLayout.Dice dice, int centerX, int centerZ) {
            this.kinds = kinds;
            this.settings = settings;
            this.terrain = terrain;
            this.banks = banks;
            this.dice = dice;
            this.centerX = centerX;
            this.centerZ = centerZ;
        }

        Optional<Plan> run() {
            for (Kind kind : of(TownLayout.Place.SQUARE)) {
                fill(kind, this::square);
            }
            if (lots.isEmpty()) {
                return Optional.empty();
            }
            for (int x = -settings.radius(); x <= settings.radius() && dry; x += STEP) {
                for (int z = -settings.radius(); z <= settings.radius() && dry; z += STEP) {
                    dry = !terrain.water(centerX + x, centerZ + z);
                }
            }
            if (!dry) {
                of(TownLayout.Place.SHORE).forEach(kind -> fill(kind, this::shore));
                of(TownLayout.Place.WATERSIDE).forEach(kind -> fill(kind, house -> around(house, 0, 0, true)));
            }
            // 住家：占地大的先挑，小的见缝插针。
            of(TownLayout.Place.ANY).stream().sorted(Comparator.comparingInt((Kind kind) -> -kind.houses().stream()
                    .mapToInt(house -> house.shape().sizeX() * house.shape().sizeZ()).max().orElse(0))).forEach(kind -> fill(kind, house -> around(house, 0, 0, false)));
            if (lots.stream().filter(lot -> lot.kind().place() == TownLayout.Place.ANY || lot.kind().place() == TownLayout.Place.SHORE).count()
                    < settings.minHouses()) {
                return Optional.empty();
            }
            of(TownLayout.Place.FIELD).forEach(kind -> fill(kind, house -> around(house, FIELD_FROM, 0, false)));
            of(TownLayout.Place.OUTSKIRTS).forEach(kind -> fill(kind, house -> around(house, EDGE_FROM, LONELY, false)));
            of(TownLayout.Place.ROADSIDE).forEach(kind -> fill(kind, house -> around(house, EDGE_FROM, 0, false)));
            Roads roads = new Roads();
            List<Cell> path = roads.lay();
            return Optional.of(new Plan(centerX, centerZ, List.copyOf(lots), path, fields(roads)));
        }

        private List<Kind> of(TownLayout.Place place) {
            return kinds.stream().filter(kind -> kind.place() == place).toList();
        }

        /** 这一类摆几间：样子轮着来，都用过一遍才重样。 */
        private void fill(Kind kind, java.util.function.Function<House, Optional<Placement>> finder) {
            int wanted = kind.min() + dice.roll(kind.max() - kind.min() + 1);
            List<House> bag = new ArrayList<>();
            int count = 0;
            for (int i = 0; i < wanted; i++) {
                if (bag.isEmpty()) {
                    bag.addAll(kind.houses());
                }
                House house = draw(bag);
                Optional<Placement> at = finder.apply(house);
                if (at.isPresent()) {
                    count++;
                    lots.add(new Lot(count == 1 ? kind.id() : kind.id() + "#" + count, kind, house, at.get()));
                }
            }
        }

        private House draw(List<House> bag) {
            int roll = dice.roll(bag.stream().mapToInt(House::weight).sum());
            for (House house : bag) {
                roll -= house.weight();
                if (roll < 0) {
                    bag.remove(house);
                    return house;
                }
            }
            throw new IllegalStateException("权重没摊完");
        }

        /** 打谷场：正中附近最平的一处。 */
        private Optional<Placement> square(House house) {
            Placement best = null;
            int least = settings.maxSlope() + 1;
            for (int i = 0; i < settings.attempts() && least > 1; i++) {
                int spread = i == 0 ? 0 : 16;
                int x = centerX + dice.roll(2 * spread + 1) - spread;
                int z = centerZ + dice.roll(2 * spread + 1) - spread;
                Placement at = HamletLayout.at(house.shape(), dice.roll(4), x, z, 0);
                Ground ground = ground(at.minX() - 1, at.minZ() - 1, at.maxX() + 1, at.maxZ() + 1);
                if (ground != null && ground.relief() < least) {
                    least = ground.relief();
                    best = raise(at, x, z, ground.level());
                }
            }
            return Optional.ofNullable(best);
        }

        /** 临水的：把附近的岸挨个量过去，近的先挑。 */
        private Optional<Placement> shore(House house) {
            record Try(int x, int z, int quarters, double order) { }
            List<Try> tries = new ArrayList<>();
            for (int x = -settings.radius(); x <= settings.radius(); x += STEP) {
                for (int z = -settings.radius(); z <= settings.radius(); z += STEP) {
                    int quarters = dice.roll(4);
                    for (int turn = 0; turn < 4; turn++) {
                        tries.add(new Try(centerX + x, centerZ + z, (quarters + turn) % 4, Math.hypot(x, z) + dice.roll(20)));
                    }
                }
            }
            tries.sort(Comparator.comparingDouble(Try::order));
            for (Try one : tries) {
                Placement at = HamletLayout.at(house.shape(), one.quarters(), one.x(), one.z(), 0);
                if (!clear(at, settings.gap())) {
                    continue;
                }
                OptionalInt level = banks.level(house, at);
                if (level.isPresent()) {
                    return Optional.of(raise(at, one.x(), one.z(), level.getAsInt()));
                }
            }
            return Optional.empty();
        }

        /** 旱地上的一间：由近到远试放，门朝庄心。from 是离庄心至少半径的几成，lonely 是离别的屋另外再空几格。 */
        private Optional<Placement> around(House house, double from, int lonely, boolean byWater) {
            int most = settings.radius();
            int least = (int) Math.round(most * from);
            for (int attempt = 0; attempt < settings.attempts(); attempt++) {
                int reach = Math.max(least, 18) + (most - Math.max(least, 18)) * (attempt + 1) / settings.attempts();
                int x = dice.roll(2 * reach + 1) - reach;
                int z = dice.roll(2 * reach + 1) - reach;
                if (Math.max(Math.abs(x), Math.abs(z)) < least) {
                    continue;
                }
                int quarters = Math.floorMod(toward(-x, -z).ordinal() - house.shape().facing().ordinal(), 4);
                Placement at = HamletLayout.at(house.shape(), quarters, centerX + x, centerZ + z, 0);
                if (!clear(at, settings.gap() + lonely) || byWater && !waterNear(at)) {
                    continue;
                }
                Ground ground = ground(at.minX() - 1, at.minZ() - 1, at.maxX() + 1, at.maxZ() + 1);
                Cell step = at.doorstep();
                if (ground == null || ground.relief() > settings.maxSlope() || terrain.water(step.x(), step.z())
                        || Math.abs(terrain.surface(step.x(), step.z()) - ground.level()) > settings.maxSlope()) {
                    continue;
                }
                return Optional.of(raise(at, centerX + x, centerZ + z, ground.level()));
            }
            return Optional.empty();
        }

        private static Placement raise(Placement at, int x, int z, int level) {
            return HamletLayout.at(at.house(), at.quarters(), x, z, level);
        }

        private HamletLayout.Side toward(int dx, int dz) {
            boolean alongX = Math.abs(dx) == Math.abs(dz) ? dice.roll(2) == 0 : Math.abs(dx) > Math.abs(dz);
            if (alongX) {
                return dx >= 0 ? HamletLayout.Side.EAST : HamletLayout.Side.WEST;
            }
            return dz >= 0 ? HamletLayout.Side.SOUTH : HamletLayout.Side.NORTH;
        }

        private boolean clear(Placement at, int gap) {
            for (Lot lot : lots) {
                Placement other = lot.at();
                if (at.minX() - gap <= other.maxX() && at.maxX() + gap >= other.minX() && at.minZ() - gap <= other.maxZ() && at.maxZ() + gap >= other.minZ()) {
                    return false;
                }
            }
            return true;
        }

        private boolean waterNear(Placement at) {
            for (int x = at.minX() - BY_WATER; x <= at.maxX() + BY_WATER; x += STEP) {
                for (int z = at.minZ() - BY_WATER; z <= at.maxZ() + BY_WATER; z += STEP) {
                    if (terrain.water(x, z)) {
                        return true;
                    }
                }
            }
            return false;
        }

        private record Ground(int level, int relief) { }

        /** 量一片地：有水为 null，否则是平均高和高差。 */
        private Ground ground(int x0, int z0, int x1, int z1) {
            int low = Integer.MAX_VALUE;
            int high = Integer.MIN_VALUE;
            long sum = 0;
            int count = 0;
            for (int x = x0; x < x1 + STEP; x += STEP) {
                for (int z = z0; z < z1 + STEP; z += STEP) {
                    int atX = Math.min(x, x1);
                    int atZ = Math.min(z, z1);
                    if (terrain.water(atX, atZ)) {
                        return null;
                    }
                    int y = terrain.surface(atX, atZ);
                    low = Math.min(low, y);
                    high = Math.max(high, y);
                    sum += y;
                    count++;
                }
            }
            return new Ground((int) Math.round((double) sum / count), high - low);
        }

        /** 田：找平地开，不压屋和路。 */
        private List<Field> fields(Roads roads) {
            int wanted = settings.minFields() + dice.roll(settings.maxFields() - settings.minFields() + 1);
            List<Field> fields = new ArrayList<>();
            int most = settings.radius() + 8;
            for (int attempt = 0; attempt < 4 * settings.attempts() && fields.size() < wanted; attempt++) {
                boolean alongX = dice.roll(2) == 0;
                int length = FIELD_SHORT + dice.roll(FIELD_LONG - FIELD_SHORT + 1);
                int sizeX = alongX ? length : FIELD_WIDTH;
                int sizeZ = alongX ? FIELD_WIDTH : length;
                int x = centerX + dice.roll(2 * most + 1) - most - sizeX / 2;
                int z = centerZ + dice.roll(2 * most + 1) - most - sizeZ / 2;
                int x1 = x + sizeX - 1;
                int z1 = z + sizeZ - 1;
                if (lots.stream().anyMatch(lot -> new Field(x, z, x1, z1, 0, alongX, 0).near(lot.at().minX(), lot.at().minZ(), lot.at().maxX(), lot.at().maxZ(), FRONT + 1))
                        || fields.stream().anyMatch(field -> field.near(x, z, x1, z1, 2)) || roads.crosses(x - 1, z - 1, x1 + 1, z1 + 1)) {
                    continue;
                }
                // 田是一整块平的，连外头一圈量，差一格以内才开。
                Ground ground = ground(x - 2, z - 2, x1 + 2, z1 + 2);
                if (ground != null && ground.relief() <= 1) {
                    fields.add(new Field(x, z, x1, z1, ground.level(), alongX, dice.roll(CROPS)));
                }
            }
            return List.copyOf(fields);
        }

        /** 屋间的土路：从打谷场往外找一遍最省力的走法，各家顺着它走回来，自然并成几条主路。 */
        private final class Roads {
            private final int reach = settings.radius() + SPARE;
            private final int side = 2 * reach + 1;
            private final boolean[] walls = new boolean[side * side];
            private final boolean[] beside = new boolean[side * side];
            private final int[] cost = new int[side * side];
            private final int[] back = new int[side * side];
            private final Set<Cell> cells = new LinkedHashSet<>();

            private int index(int x, int z) {
                int dx = x - centerX + reach;
                int dz = z - centerZ + reach;
                return dx < 0 || dz < 0 || dx >= side || dz >= side ? -1 : dz * side + dx;
            }

            private Cell cell(int index) {
                return new Cell(centerX - reach + index % side, centerZ - reach + index / side);
            }

            List<Cell> lay() {
                for (Lot lot : lots) {
                    Placement at = lot.at();
                    for (int x = at.minX() - 1; x <= at.maxX() + 1; x++) {
                        for (int z = at.minZ() - 1; z <= at.maxZ() + 1; z++) {
                            int index = index(x, z);
                            if (index >= 0) {
                                (at.contains(x, z) ? walls : beside)[index] = true;
                            }
                        }
                    }
                }
                spread(front(lots.getFirst().at()));
                List<Lot> cut = new ArrayList<>();
                for (Lot lot : lots) {
                    List<Cell> front = front(lot.at());
                    int from = front.isEmpty() ? -1 : index(front.getLast().x(), front.getLast().z());
                    if (from < 0 || cost[from] == Integer.MAX_VALUE) {
                        // 走不到打谷场的（隔着水）不留：没有路的屋不像有人住。
                        cut.add(lot);
                        continue;
                    }
                    front.forEach(this::pave);
                    for (int at = from; back[at] != at; at = back[at]) {
                        pave(cell(at));
                    }
                    if (lot.kind().place() == TownLayout.Place.ROADSIDE) {
                        trail(front.getLast());
                    }
                }
                lots.removeAll(cut);
                return List.copyOf(cells);
            }

            /** 门前直着的几格，碰到水、别家就停。 */
            private List<Cell> front(Placement at) {
                List<Cell> front = new ArrayList<>();
                Cell step = at.doorstep();
                for (int i = 0; i < FRONT; i++) {
                    Cell cell = new Cell(step.x() + i * at.facing().dx, step.z() + i * at.facing().dz);
                    int index = index(cell.x(), cell.z());
                    if (index < 0 || walls[index] || terrain.water(cell.x(), cell.z())) {
                        break;
                    }
                    front.add(cell);
                }
                return front;
            }

            private void spread(List<Cell> from) {
                Arrays.fill(cost, Integer.MAX_VALUE);
                record Reached(int index, int cost) { }
                PriorityQueue<Reached> open = new PriorityQueue<>(Comparator.comparingInt(Reached::cost));
                for (Cell cell : from) {
                    int index = index(cell.x(), cell.z());
                    cost[index] = 0;
                    back[index] = index;
                    open.add(new Reached(index, 0));
                }
                // 每四格见方一个随机的难走程度，路才弯得自然。
                int patches = side / STEP + 1;
                int[] rough = new int[patches * patches];
                for (int i = 0; i < rough.length; i++) {
                    rough[i] = dice.roll(8);
                }
                while (!open.isEmpty()) {
                    Reached here = open.poll();
                    if (here.cost() != cost[here.index()]) {
                        continue;
                    }
                    Cell cell = cell(here.index());
                    int high = terrain.surface(cell.x(), cell.z());
                    for (HamletLayout.Side way : HamletLayout.Side.values()) {
                        int x = cell.x() + way.dx;
                        int z = cell.z() + way.dz;
                        int next = index(x, z);
                        if (next < 0 || walls[next] || terrain.water(x, z)) {
                            continue;
                        }
                        int climb = Math.abs(terrain.surface(x, z) - high);
                        int total = here.cost() + 10 + rough[next / side / STEP * patches + next % side / STEP] + 20 * climb * climb + (beside[next] ? 25 : 0);
                        if (total < cost[next]) {
                            cost[next] = total;
                            back[next] = here.index();
                            open.add(new Reached(next, total));
                        }
                    }
                }
            }

            /** 路亭往外的一截，越走越淡。 */
            private void trail(Cell from) {
                int dx = from.x() - centerX;
                int dz = from.z() - centerZ;
                boolean alongX = Math.abs(dx) >= Math.abs(dz);
                int stepX = alongX ? Integer.signum(dx) : 0;
                int stepZ = alongX ? 0 : Integer.signum(dz);
                // 亭子就在出庄方向上，先往旁边让开它再出去。
                int aside = 0;
                Lot pavilion = lots.stream().filter(lot -> lot.kind().place() == TownLayout.Place.ROADSIDE).findFirst().orElseThrow();
                Placement at = pavilion.at();
                int width = 1 + (alongX ? at.maxZ() - from.z() : at.maxX() - from.x()) + 1;
                for (; aside < width; aside++) {
                    pave(new Cell(from.x() + (alongX ? 0 : aside), from.z() + (alongX ? aside : 0)));
                }
                int startX = from.x() + (alongX ? 0 : aside);
                int startZ = from.z() + (alongX ? aside : 0);
                int length = FRONT + (alongX ? at.sizeX() : at.sizeZ()) + TRAIL;
                for (int i = 0; i <= length; i++) {
                    if (dice.roll(length) >= i - length / 2) {
                        pave(new Cell(startX + stepX * i, startZ + stepZ * i));
                    }
                }
            }

            /** 路两格宽。 */
            private void pave(Cell at) {
                for (int dx = 0; dx <= 1; dx++) {
                    for (int dz = 0; dz <= 1; dz++) {
                        int index = index(at.x() + dx, at.z() + dz);
                        if (index >= 0 && !walls[index] && !terrain.water(at.x() + dx, at.z() + dz)) {
                            cells.add(new Cell(at.x() + dx, at.z() + dz));
                        }
                    }
                }
            }

            boolean crosses(int x0, int z0, int x1, int z1) {
                for (int x = x0; x <= x1; x++) {
                    for (int z = z0; z <= z1; z++) {
                        if (cells.contains(new Cell(x, z))) {
                            return true;
                        }
                    }
                }
                return false;
            }
        }
    }
}
