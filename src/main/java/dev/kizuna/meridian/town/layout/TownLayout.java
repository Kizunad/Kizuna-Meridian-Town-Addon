package dev.kizuna.meridian.town.layout;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * 小镇布局纯函数：输入只有种子和建筑表，不碰世界、不碰静态可变状态，工作线程里随便调，同输入必同输出。
 * 坐标都相对镇西北角，x 向东、z 向南；高由 {@link TownTerrace} 定。
 * <p>
 * 十字大街把镇分成四角。大宅院（{@link Place#CORNER}：客栈、镖局）各占一角、贴着十字口；四角从东西大街往外一排排摆屋，
 * 屋门都朝大街那边：头一排直接临街，后面几排临排间横巷。屋门前留 {@link #FRONT} 格，街巷和屋基有高差时台阶落在这里。
 * 一排按宽切成几段（{@link #SEGMENT}），一段一个台面，段与段之间也留 {@link #FRONT} 格。
 */
public final class TownLayout {
    /** 镇的边长（格）。连外圈接坡都在结构起点 ±8 区块以内。 */
    public static final int SIDE = 192;
    /** 大街宽。 */
    public static final int STREET = 5;
    /** 横巷宽。 */
    public static final int LANE = 3;
    /** 屋门到街巷留几格：台阶、石级落在这几格里；台面之间也隔这么多。 */
    public static final int FRONT = 3;
    /** 同一段里屋和屋之间留几格。 */
    static final int GAP = 1;
    /** 一段（一个台面）最多多宽；单独一间比它宽的自成一段。 */
    static final int SEGMENT = 30;
    /** 镇边留白：里头 {@link #GATE_DEPTH} 格放镇门牌坊。 */
    static final int MARGIN = 9;
    /** 镇门牌坊占镇边几格深。 */
    public static final int GATE_DEPTH = 5;
    /** 城门在镇界外几格（路网接这里）。 */
    public static final int GATE_OUT = 2;
    /** 一排最深多少（不算大宅院）。 */
    static final int ROW_DEPTH = 26;
    /** 头一排以外的横排：深度一共能用的格数，角上近大街的 0 到 {@code SPAN - 1}。 */
    static final int SPAN = SIDE / 2 - STREET / 2 - FRONT - MARGIN - 1;

    public enum Place {
        /** 大宅院：占一角。 */
        CORNER,
        /** 临大街优先：铺子、茶亭。 */
        STREET,
        /** 哪排都行：民居、祠堂。 */
        ANY,
        /** 镇门：四头各一座，横跨大街。 */
        GATE,
        /** 街灯：立在街巷边屋门前的空地上（{@link TownLayout#lamps}），不占地、不算屋。 */
        LAMP,
        /** 屋后、背巷和镇边的灯：街灯照不到的空地上补（{@link TownLayout#backLamps}），灯下要能走人。 */
        BACK_LAMP,
        /** 贴墙挂灯：屋背面正中，背靠屋朝外（{@link TownLayout#wallLamps}）。 */
        WALL_LAMP,
        /** 水井：离十字口最近的一片空地，一座镇一口（{@link TownLayout#yards}）。 */
        WELL,
        /** 茶摊棚：街巷边一片空地，朝着街巷（{@link TownLayout#yards}）。 */
        TEASTALL,
        /** 告示板：十字口旁一处，朝大街；和街灯一样不占地（{@link TownLayout#nooks}）。 */
        BOARD,
        /** 拴马桩：每座镇门里侧街边一处，朝大街。 */
        TETHER,
        /** 打谷场：庄子正中。从这里往下只有庄子用（{@link RuralLayout}），十字大街的镇不摆。 */
        SQUARE,
        /** 只落真水边：正面踩岸，背面在水里。 */
        SHORE,
        /** 旱地上，但要靠着水。 */
        WATERSIDE,
        /** 田头。 */
        FIELD,
        /** 庄外，离人家远远的。 */
        OUTSKIRTS,
        /** 出庄的路边。 */
        ROADSIDE
    }

    /** 建筑的一个样子：宽是门面那边。 */
    public record Variant(String id, int width, int depth, int weight) { }

    /** 一类建筑：一座镇最少、最多几座；min 凑满以后剩下的地按 weight 随机填到 max。 */
    public record Kind(String id, Place place, int min, int max, int weight, List<Variant> variants) {
        public Kind {
            variants = List.copyOf(variants);
        }
    }

    public record Box(int x0, int z0, int x1, int z1) {
        public boolean overlaps(Box o) {
            return x0 <= o.x1 && o.x0 <= x1 && z0 <= o.z1 && o.z0 <= z1;
        }

        public boolean contains(int x, int z) {
            return x >= x0 && x <= x1 && z >= z0 && z <= z1;
        }

        public Box grow(int by) {
            return new Box(x0 - by, z0 - by, x1 + by, z1 + by);
        }

        public int cx() {
            return (x0 + x1) >> 1;
        }

        public int cz() {
            return (z0 + z1) >> 1;
        }
    }

    /** 门朝哪边。 */
    public enum Facing { NORTH, SOUTH, WEST, EAST }

    /** 一块地：名字（同类第一座就叫类名，后面的带 #2、#3）、哪个样子、门朝哪、占哪片格。 */
    public record Lot(String name, Kind kind, Variant variant, Facing front, Box box) { }

    /**
     * @param lots    全部屋（含镇门）
     * @param lanes   横巷和大宅院旁的夹巷（大街不在里头）
     * @param zones   台面分区：每段屋占的那一片，互不重叠
     * @param missing 建筑表里要求至少几座、这座镇却没放下的（正常为空）
     */
    public record Plan(List<Lot> lots, List<Box> lanes, List<Box> zones, List<String> missing) { }

    /** 一角的局部坐标：a 从南北大街往外、b 从东西大街往外，都从 0 起。 */
    private record Quad(int sx, int sz) {
        private static int world(int sign, int away) {
            int edge = STREET / 2 + 1 + FRONT + away;
            return SIDE / 2 + sign * edge;
        }

        Box box(int a0, int b0, int a1, int b1) {
            int xa = world(sx, a0);
            int xb = world(sx, a1);
            int za = world(sz, b0);
            int zb = world(sz, b1);
            return new Box(Math.min(xa, xb), Math.min(za, zb), Math.max(xa, xb), Math.max(za, zb));
        }

        Facing front() {
            return sz < 0 ? Facing.SOUTH : Facing.NORTH;
        }
    }

    private final Random random;
    private final List<Kind> kinds;
    private final Map<String, Integer> placed = new HashMap<>();
    private final Map<String, String> lastVariant = new HashMap<>();
    private final List<Lot> lots = new ArrayList<>();
    private final List<Box> lanes = new ArrayList<>();
    private final List<Box> zones = new ArrayList<>();
    /** 还没放下的必有建筑，临街的在前。 */
    private final List<Kind> due = new ArrayList<>();
    private String lastKind = "";

    private TownLayout(long seed, List<Kind> kinds) {
        this.random = new Random(seed ^ 0x6D65726964696E4CL);
        this.kinds = List.copyOf(kinds);
    }

    public static Plan plan(long seed, List<Kind> kinds) {
        return new TownLayout(seed, kinds).run();
    }

    private Plan run() {
        List<Quad> quads = new ArrayList<>(List.of(new Quad(-1, -1), new Quad(1, -1), new Quad(-1, 1), new Quad(1, 1)));
        Collections.shuffle(quads, random);
        List<Kind> estates = new ArrayList<>();
        for (Kind kind : kinds) {
            for (int i = 0; i < kind.min(); i++) {
                if (kind.place() == Place.CORNER) {
                    estates.add(kind);
                } else if (kind.place() == Place.STREET || kind.place() == Place.ANY) {
                    due.add(kind);
                }
            }
        }
        Collections.shuffle(due, random);
        due.sort(java.util.Comparator.comparing(Kind::place));
        // 先摆四角的大宅院，再摆各角头一排（临街），最后摆后面几排：铺子先占满大街两边。
        List<Runnable> back = new ArrayList<>();
        for (int i = 0; i < quads.size(); i++) {
            Quad quad = quads.get(i);
            if (i < estates.size()) {
                corner(quad, estates.get(i), back);
            } else {
                int depth = row(quad, 0, SPAN - 1, 0, SPAN - 1, true);
                back.add(() -> rows(quad, 0, SPAN - 1, depth, SPAN - 1));
            }
        }
        back.forEach(Runnable::run);
        gates();
        List<String> missing = new ArrayList<>(due.stream().map(Kind::id).toList());
        estates.stream().skip(quads.size()).map(Kind::id).forEach(missing::add);
        return new Plan(List.copyOf(lots), List.copyOf(lanes), List.copyOf(zones), List.copyOf(missing));
    }

    /** 一角里放一座大宅院：贴着十字口，旁边隔一条夹巷再摆屋，后面照常一排排摆。 */
    private void corner(Quad quad, Kind kind, List<Runnable> back) {
        Variant variant = pick(kind);
        Box box = quad.box(0, 0, variant.width() - 1, variant.depth() - 1);
        add(kind, variant, quad.front(), box);
        zones.add(box);
        // 夹巷：两边各离屋 FRONT 格，从大街通到宅院后头那条横巷。
        int alley = variant.width() + FRONT;
        int beside = alley + LANE + FRONT;
        int behind = variant.depth() + GAP;
        int depth = beside < SPAN ? row(quad, beside, SPAN - 1, 0, variant.depth() - 1, true) : 0;
        if (beside < SPAN) {
            lanes.add(quad.box(alley, -FRONT, alley + LANE - 1, behind + LANE - 1));
        }
        back.add(() -> {
            if (depth > 0) {
                rows(quad, beside, SPAN - 1, depth, variant.depth() - 1);
            }
            rows(quad, 0, SPAN - 1, behind, SPAN - 1);
        });
    }

    /** 从 b 起往外一排排摆，每排前头一条横巷，摆不下为止。 */
    private void rows(Quad quad, int a0, int a1, int b, int b1) {
        while (true) {
            int front = b + LANE + FRONT;
            int next = front > b1 ? front : row(quad, a0, a1, front, b1, false);
            if (next == front) {
                return;
            }
            // 横巷往里通到大街（或宅院旁的夹巷）。
            lanes.add(quad.box(a0 - FRONT, b, a1, b + LANE - 1));
            b = next;
        }
    }

    /** 摆一排，门前线在 b0，不许超过 b1；返回这排后头下一条横巷的起头（一间也没摆下时返回 b0）。 */
    private int row(Quad quad, int a0, int a1, int b0, int b1, boolean street) {
        int a = a0;
        int deepest = 0;
        int segment = a0;
        int segmentDepth = 0;
        int limit = Math.min(ROW_DEPTH, b1 - b0 + 1);
        while (a <= a1) {
            Pick pick = next(street, a1 - a + 1, limit);
            if (pick == null) {
                break;
            }
            Variant variant = pick.variant();
            if (a > segment && a + variant.width() - segment > SEGMENT) {
                // 换一段台面：空出放石级的地方，放不下这间就再挑窄的。
                zones.add(quad.box(segment, b0, a - GAP - 1, b0 + segmentDepth - 1));
                int next = a - GAP + FRONT;
                segment = next;
                segmentDepth = 0;
                if (next + variant.width() - 1 > a1) {
                    a = next;
                    if (narrowest(limit) > a1 - a + 1) {
                        break;
                    }
                    continue;
                }
                a = next;
            }
            pick.take();
            add(pick.kind(), variant, quad.front(), quad.box(a, b0, a + variant.width() - 1, b0 + variant.depth() - 1));
            segmentDepth = Math.max(segmentDepth, variant.depth());
            deepest = Math.max(deepest, variant.depth());
            a += variant.width() + GAP;
        }
        if (segmentDepth > 0) {
            zones.add(quad.box(segment, b0, a - GAP - 1, b0 + segmentDepth - 1));
        }
        return deepest == 0 ? b0 : b0 + deepest + GAP;
    }

    private int narrowest(int depth) {
        return kinds.stream().filter(kind -> kind.place() == Place.STREET || kind.place() == Place.ANY)
                .flatMap(kind -> kind.variants().stream()).filter(v -> v.depth() <= depth).mapToInt(Variant::width).min().orElse(Integer.MAX_VALUE);
    }

    /** 挑中的一间；take 之前不记账。 */
    private final class Pick {
        private final Kind kind;
        private final Variant variant;
        private final boolean required;

        Pick(Kind kind, Variant variant, boolean required) {
            this.kind = kind;
            this.variant = variant;
            this.required = required;
        }

        Kind kind() {
            return kind;
        }

        Variant variant() {
            return variant;
        }

        void take() {
            if (required) {
                due.remove(kind);
            }
        }
    }

    /**
     * 下一间摆什么：先摆必有的（临街的排摆铺子；后排只摆不挑地方的，铺子临街摆不下时才轮到后排），再按权重补，
     * 不和刚摆的那间同一个样子。width、depth 是还剩的地方。
     */
    private Pick next(boolean street, int width, int depth) {
        for (Kind kind : List.copyOf(due)) {
            Variant variant = fitting(kind, width, depth);
            if (variant != null) {
                return new Pick(kind, variant, true);
            }
        }
        List<Kind> open = new ArrayList<>();
        int total = 0;
        for (Kind kind : kinds) {
            boolean right = kind.place() == Place.ANY || kind.place() == Place.STREET && street;
            boolean promised = due.contains(kind);
            if (right && !promised && kind.weight() > 0 && placed.getOrDefault(kind.id(), 0) < kind.max()
                    && kind.variants().stream().anyMatch(v -> v.width() <= width && v.depth() <= depth)
                    && !(kind.place() == Place.STREET && kind.id().equals(lastKind))) {
                open.add(kind);
                total += kind.weight();
            }
        }
        if (total == 0) {
            return null;
        }
        int roll = random.nextInt(total);
        for (Kind kind : open) {
            roll -= kind.weight();
            if (roll < 0) {
                return new Pick(kind, fitting(kind, width, depth), false);
            }
        }
        throw new IllegalStateException("权重没摊完");
    }

    /** 放得下的样子里按权重挑一个，有得挑就不和同类上一座重样；都放不下为空。 */
    private Variant fitting(Kind kind, int width, int depth) {
        List<Variant> open = new ArrayList<>(kind.variants().stream().filter(v -> v.width() <= width && v.depth() <= depth).toList());
        if (open.size() > 1) {
            open.removeIf(v -> v.id().equals(lastVariant.get(kind.id())));
        }
        return open.isEmpty() ? null : weighted(open);
    }

    private Variant pick(Kind kind) {
        return weighted(kind.variants());
    }

    private Variant weighted(List<Variant> open) {
        int roll = random.nextInt(open.stream().mapToInt(Variant::weight).sum());
        for (Variant variant : open) {
            roll -= variant.weight();
            if (roll < 0) {
                return variant;
            }
        }
        throw new IllegalStateException("权重没摊完");
    }

    private void add(Kind kind, Variant variant, Facing front, Box box) {
        int n = placed.merge(kind.id(), 1, Integer::sum);
        lots.add(new Lot(n == 1 ? kind.id() : kind.id() + "#" + n, kind, variant, front, box));
        lastVariant.put(kind.id(), variant.id());
        lastKind = kind.id();
    }

    /** 四头的镇门：横跨大街，外沿贴着镇界。 */
    private void gates() {
        for (Kind kind : kinds) {
            if (kind.place() != Place.GATE) {
                continue;
            }
            for (Facing side : Facing.values()) {
                Variant variant = pick(kind);
                int from = SIDE / 2 - variant.width() / 2;
                int to = from + variant.width() - 1;
                int deep = variant.depth() - 1;
                Box box = switch (side) {
                    case NORTH -> new Box(from, 0, to, deep);
                    case SOUTH -> new Box(from, SIDE - 1 - deep, to, SIDE - 1);
                    case WEST -> new Box(0, from, deep, to);
                    case EAST -> new Box(SIDE - 1 - deep, from, SIDE - 1, to);
                };
                add(kind, variant, side, box);
            }
            return;
        }
    }

    /** 街边小件（告示板、拴马桩）留多宽、多深：深不出屋门到街巷那几格。 */
    static final int NOOK_WIDTH = 5;
    static final int NOOK_DEPTH = FRONT;
    /** 拴马桩从镇门牌坊往里最多找多远。 */
    static final int TETHER_REACH = 40;

    /** 一处街边小件：哪种、正面朝哪、留出来的那片格。 */
    public record Nook(Place place, Facing front, Box box) { }

    /** 各格的高，坐标相对镇西北角。 */
    @FunctionalInterface
    public interface Level {
        int at(int x, int z);
    }

    /**
     * 告示板和拴马桩的位置：贴着大街边、正面朝街，不挡门前石级、不压屋和街巷，只挑一般平的地方；找不到就不放。
     * doors 同 {@link #lamps}。
     */
    public static List<Nook> nooks(Plan plan, int[] doors, Level level) {
        int mid = SIDE / 2;
        int edge = STREET / 2 + 1;
        List<Box> taken = taken(plan, doors);
        List<Nook> out = new ArrayList<>();
        // 告示板：从十字口沿东西大街往外找，四边里离十字口最近的那处。
        search:
        for (int away = 0; away < SIDE / 4; away++) {
            for (int sz : new int[] {1, -1}) {
                for (int sx : new int[] {1, -1}) {
                    Nook nook = nook(Place.BOARD, true, mid + sx * (edge + away), sx, mid + sz * edge, sz);
                    if (fits(nook.box(), taken, level)) {
                        out.add(nook);
                        taken.add(nook.box());
                        break search;
                    }
                }
            }
        }
        for (Facing gate : Facing.values()) {
            boolean alongX = gate == Facing.WEST || gate == Facing.EAST;
            int inward = gate == Facing.WEST || gate == Facing.NORTH ? 1 : -1;
            int start = inward > 0 ? GATE_DEPTH + 1 : SIDE - 2 - GATE_DEPTH;
            tether:
            for (int step = 0; step < TETHER_REACH; step++) {
                for (int side : new int[] {1, -1}) {
                    Nook nook = nook(Place.TETHER, alongX, start + inward * step, inward, mid + side * edge, side);
                    if (fits(nook.box(), taken, level)) {
                        out.add(nook);
                        taken.add(nook.box());
                        break tether;
                    }
                }
            }
        }
        return out;
    }

    /** 沿街从 along 往 way 那头占 {@link #NOOK_WIDTH} 格，从街边 across 往 side 那边占 {@link #NOOK_DEPTH} 格，正面朝街。 */
    private static Nook nook(Place place, boolean alongX, int along, int way, int across, int side) {
        int far = along + way * (NOOK_WIDTH - 1);
        int back = across + side * (NOOK_DEPTH - 1);
        int a0 = Math.min(along, far);
        int a1 = Math.max(along, far);
        int b0 = Math.min(across, back);
        int b1 = Math.max(across, back);
        return alongX ? new Nook(place, side > 0 ? Facing.NORTH : Facing.SOUTH, new Box(a0, b0, a1, b1))
                : new Nook(place, side > 0 ? Facing.WEST : Facing.EAST, new Box(b0, a0, b1, a1));
    }

    private static boolean fits(Box box, List<Box> taken, Level level) {
        if (taken.stream().anyMatch(box::overlaps)) {
            return false;
        }
        int flat = level.at(box.x0(), box.z0());
        for (int z = box.z0(); z <= box.z1(); z++) {
            for (int x = box.x0(); x <= box.x1(); x++) {
                if (level.at(x, z) != flat) {
                    return false;
                }
            }
        }
        return true;
    }

    /** 街巷、屋和门前石级占着的地方。 */
    private static List<Box> taken(Plan plan, int[] doors) {
        int mid = SIDE / 2;
        List<Box> taken = new ArrayList<>(plan.lanes());
        plan.lots().forEach(lot -> taken.add(lot.box()));
        taken.add(new Box(mid - STREET / 2, 0, mid + STREET / 2, SIDE - 1));
        taken.add(new Box(0, mid - STREET / 2, SIDE - 1, mid + STREET / 2));
        for (int i = 0; i + 3 < doors.length; i += 4) {
            int x = doors[i] + doors[i + 2] * (FRONT - 1);
            int z = doors[i + 1] + doors[i + 3] * (FRONT - 1);
            taken.add(new Box(Math.min(doors[i], x), Math.min(doors[i + 1], z), Math.max(doors[i], x), Math.max(doors[i + 1], z)).grow(1));
        }
        return taken;
    }

    /** 街灯占几格见方、同一条街边两盏至少隔几格、离门前石级几格。 */
    public static final int LAMP = 3;
    static final int LAMP_EVERY = 11;

    /**
     * 街灯的位置（中心格）：沿两条大街两边、每条横巷靠屋门那边，隔 {@link #LAMP_EVERY} 格左右一盏；
     * 不挡门前石级、不压街巷和 nooks。doors 四个数一组：门前头一格的 x、z 和往外的方向。
     */
    public static List<int[]> lamps(Plan plan, int[] doors, List<Nook> nooks) {
        int mid = SIDE / 2;
        int aside = STREET / 2 + 1 + FRONT / 2;
        List<Box> taken = taken(plan, doors);
        nooks.forEach(nook -> taken.add(nook.box()));
        List<int[]> out = new ArrayList<>();
        for (int side : new int[] {-1, 1}) {
            line(out, taken, GATE_DEPTH + 1, SIDE - 2 - GATE_DEPTH, mid + side * aside, true);
            line(out, taken, GATE_DEPTH + 1, SIDE - 2 - GATE_DEPTH, mid + side * aside, false);
        }
        for (Box lane : plan.lanes()) {
            if (lane.x1() - lane.x0() > lane.z1() - lane.z0()) {
                line(out, taken, lane.x0() + 1, lane.x1() - 1, lane.cz() < mid ? lane.z0() - 1 - FRONT / 2 : lane.z1() + 1 + FRONT / 2, true);
            }
        }
        return out;
    }

    /** 沿一条线从 from 到 to 摆灯；alongX 时线是东西向的，fixed 是另一个坐标。 */
    private static void line(List<int[]> out, List<Box> taken, int from, int to, int fixed, boolean alongX) {
        int next = from;
        for (int t = from; t <= to; t++) {
            if (t < next) {
                continue;
            }
            int[] at = alongX ? new int[] {t, fixed} : new int[] {fixed, t};
            Box box = new Box(at[0], at[1], at[0], at[1]).grow(LAMP / 2);
            if (taken.stream().noneMatch(box::overlaps)) {
                out.add(at);
                taken.add(box);
                next = t + LAMP_EVERY;
            }
        }
    }

    /** 水井、茶摊占几格见方；茶摊离它朝着的街巷最多几格。 */
    static final int YARD = 5;
    static final int YARD_NEAR = FRONT;

    /** 水井和茶摊的位置：四边都留得出一格走道的空地里，离十字口最近的；茶摊还要正对着近处的街巷。找不到就不放。 */
    public static List<Nook> yards(Plan plan, int[] doors, List<Nook> nooks, Level level) {
        int mid = SIDE / 2;
        List<Box> streets = new ArrayList<>(plan.lanes());
        streets.add(new Box(mid - STREET / 2, 0, mid + STREET / 2, SIDE - 1));
        streets.add(new Box(0, mid - STREET / 2, SIDE - 1, mid + STREET / 2));
        List<Box> taken = taken(plan, doors);
        nooks.forEach(nook -> taken.add(nook.box()));
        List<Box> spots = new ArrayList<>();
        for (int z = 1; z < SIDE - YARD; z++) {
            for (int x = 1; x < SIDE - YARD; x++) {
                spots.add(new Box(x, z, x + YARD - 1, z + YARD - 1));
            }
        }
        spots.sort(java.util.Comparator.comparingInt(box -> Math.abs(box.cx() - mid) + Math.abs(box.cz() - mid)));
        List<Nook> out = new ArrayList<>();
        for (Place place : new Place[] {Place.TEASTALL, Place.WELL}) {
            search:
            for (Box box : spots) {
                if (!fits(box, taken, level) || plan.lots().stream().anyMatch(lot -> lot.box().overlaps(box.grow(1)))) {
                    continue;
                }
                for (Facing front : Facing.values()) {
                    int dx = front == Facing.WEST ? -1 : front == Facing.EAST ? 1 : 0;
                    int dz = front == Facing.NORTH ? -1 : front == Facing.SOUTH ? 1 : 0;
                    Box ahead = new Box(box.x0() + dx * YARD_NEAR, box.z0() + dz * YARD_NEAR, box.x1() + dx * YARD_NEAR, box.z1() + dz * YARD_NEAR);
                    if (place == Place.WELL || streets.stream().anyMatch(ahead::overlaps)) {
                        out.add(new Nook(place, front, box));
                        taken.add(box.grow(1));
                        break search;
                    }
                }
            }
        }
        return out;
    }

    /** 贴墙灯：屋背面正中往外两格，朝外；那里街灯已经照得到、放不下或不平的不放。 */
    public static List<Nook> wallLamps(Plan plan, int[] doors, List<Nook> nooks, List<int[]> lit, Level level) {
        List<Box> taken = taken(plan, doors);
        nooks.forEach(nook -> taken.add(nook.box()));
        boolean[] walls = walls(plan);
        Reach reach = new Reach(walls, heights(level));
        boolean[] bright = new boolean[SIDE * SIDE];
        for (int[] at : lit) {
            taken.add(new Box(at[0], at[1], at[0], at[1]).grow(LAMP / 2));
            reach.light(at[1] * SIDE + at[0], bright);
        }
        List<Nook> out = new ArrayList<>();
        for (Lot lot : plan.lots()) {
            if (lot.kind().place() == Place.GATE) {
                continue;
            }
            boolean south = lot.front() == Facing.NORTH;
            int x = lot.box().cx();
            int z = south ? lot.box().z1() + 1 : lot.box().z0() - 1;
            Box box = south ? new Box(x, z, x, z + 1) : new Box(x, z - 1, x, z);
            if (box.z0() < 0 || box.z1() >= SIDE || bright[z * SIDE + x] || !fits(box, taken, level)) {
                continue;
            }
            out.add(new Nook(Place.WALL_LAMP, south ? Facing.SOUTH : Facing.NORTH, box));
            taken.add(box.grow(1));
            reach.light(z * SIDE + x, bright);
        }
        return out;
    }

    /** 屋占的格（牌坊下能走，不算）。 */
    private static boolean[] walls(Plan plan) {
        boolean[] walls = new boolean[SIDE * SIDE];
        plan.lots().stream().filter(lot -> lot.kind().place() != Place.GATE).map(Lot::box).forEach(box -> {
            for (int z = box.z0(); z <= box.z1(); z++) {
                for (int x = box.x0(); x <= box.x1(); x++) {
                    walls[z * SIDE + x] = true;
                }
            }
        });
        return walls;
    }

    private static int[] heights(Level level) {
        int[] heights = new int[SIDE * SIDE];
        for (int i = 0; i < heights.length; i++) {
            heights[i] = level.at(i % SIDE, i / SIDE);
        }
        return heights;
    }

    /** 一盏灯顺着空地照出去几格（灯笼 15 级，挂在三格高，留两级给拐角和台阶）。 */
    static final int LAMP_REACH = 11;

    /**
     * 屋后、背巷、镇边补灯的位置（中心格）：从街灯照不到的空地里挑，每次挑附近能多照亮最多格的一处，直到没有放得下的地方。
     * lit 是已经摆好的灯（街灯、贴墙灯）的中心格。光绕着屋走、上下台阶也算路程。
     */
    public static List<int[]> backLamps(Plan plan, int[] doors, List<Nook> nooks, List<int[]> lit, Level level) {
        boolean[] walls = walls(plan);
        Reach reach = new Reach(walls, heights(level));
        List<Box> taken = taken(plan, doors);
        nooks.forEach(nook -> taken.add(nook.box()));
        lit.forEach(at -> taken.add(new Box(at[0], at[1], at[0], at[1]).grow(LAMP / 2)));
        boolean[] bright = new boolean[SIDE * SIDE];
        lit.forEach(at -> reach.light(at[1] * SIDE + at[0], bright));
        List<int[]> out = new ArrayList<>();
        for (int cell = 0; cell < bright.length; cell++) {
            if (bright[cell] || walls[cell]) {
                continue;
            }
            int best = -1;
            int most = 0;
            int[] lights = {};
            for (int spot : reach.from(cell)) {
                int x = spot % SIDE;
                int z = spot / SIDE;
                if (x < 1 || z < 1 || x > SIDE - 2 || z > SIDE - 2 || !fits(new Box(x, z, x, z).grow(LAMP / 2), taken, level)) {
                    continue;
                }
                int[] reached = reach.from(spot);
                int fresh = 0;
                for (int at : reached) {
                    fresh += bright[at] ? 0 : 1;
                }
                if (fresh > most) {
                    most = fresh;
                    best = spot;
                    lights = reached;
                }
            }
            if (best >= 0) {
                out.add(new int[] {best % SIDE, best / SIDE});
                taken.add(new Box(best % SIDE, best / SIDE, best % SIDE, best / SIDE).grow(LAMP / 2));
                for (int at : lights) {
                    bright[at] = true;
                }
            }
        }
        return out;
    }

    /** 从一格顺着空地走 {@link #LAMP_REACH} 格以内到得了的格，每升降一格多算一步。找灯位要算上万次，数组反复用。 */
    private static final class Reach {
        private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        private final boolean[] walls;
        private final int[] heights;
        private final int[] cost = new int[SIDE * SIDE];
        private final int[][] rings = new int[LAMP_REACH + 1][4 * SIDE];
        private final int[] sizes = new int[LAMP_REACH + 1];
        private final int[] cells = new int[(2 * LAMP_REACH + 1) * (2 * LAMP_REACH + 1)];

        Reach(boolean[] walls, int[] heights) {
            this.walls = walls;
            this.heights = heights;
            Arrays.fill(cost, Integer.MAX_VALUE);
        }

        /** 到得了的格，由近到远；同样的远近按走到的先后。 */
        int[] from(int start) {
            Arrays.fill(sizes, 0);
            int count = 0;
            push(0, start);
            for (int far = 0; far <= LAMP_REACH; far++) {
                for (int i = 0; i < sizes[far]; i++) {
                    int cell = rings[far][i];
                    if (cost[cell] != far) {
                        continue;
                    }
                    cells[count++] = cell;
                    int x = cell % SIDE;
                    int z = cell / SIDE;
                    for (int[] side : SIDES) {
                        int nx = x + side[0];
                        int nz = z + side[1];
                        int next = nz * SIDE + nx;
                        if (nx < 0 || nz < 0 || nx >= SIDE || nz >= SIDE || walls[next]) {
                            continue;
                        }
                        int total = far + 1 + Math.abs(heights[next] - heights[cell]);
                        if (total <= LAMP_REACH && total < cost[next]) {
                            push(total, next);
                        }
                    }
                }
            }
            int[] out = Arrays.copyOf(cells, count);
            for (int cell : out) {
                cost[cell] = Integer.MAX_VALUE;
            }
            return out;
        }

        private void push(int far, int cell) {
            if (sizes[far] == rings[far].length) {
                rings[far] = Arrays.copyOf(rings[far], 2 * sizes[far]);
            }
            cost[cell] = far;
            rings[far][sizes[far]++] = cell;
        }

        void light(int start, boolean[] bright) {
            for (int cell : from(start)) {
                bright[cell] = true;
            }
        }
    }
}
