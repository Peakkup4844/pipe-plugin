package com.peakkup.pipeplugin;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Directional;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/**
 * พิสูจน์ว่า {@link PipeRouter} (เดินด้วยเลข index) คืนผลเหมือน {@link LegacyPipeRouter} (รุ่นเดิมที่เดิน
 * Block/Location) ทุกประการ — output ตัวเดียวกัน (instance เดียวกัน) ลำดับเดียวกัน — บนท่อสุ่มจำนวนมาก
 *
 * <p>ท่อหลักสร้างด้วย {@link NetworkDiscovery} ตัวจริง ข้อมูลจึงหน้าตาเดียวกับ production (เช่น output piston
 * ที่ติดกระจกหลายก้อนถูกแขวนใต้ทุกก้อน) สุ่มครบ: input หันได้ทั้ง 6 ทิศ, ท่อแตกกิ่ง / วนเป็นวง / ขึ้นลงแนวดิ่ง,
 * output หลายตัวบนกระจกก้อนเดียว, piston ที่ติดกระจก 2-3 ก้อน, piston หลอกที่ไม่ได้หันเข้ากล่อง, frame บน
 * กระจก / input / output (และบนบล็อกที่ไม่ใช่ gate ซึ่งต้องไม่มีผล), ไอเทมสุ่ม ทั้งสองโหมด แล้วเสริมด้วย
 * ท่อประกอบมือแบบที่ discover ไม่มีวันสร้าง เพื่อครอบ "ทุก PipeNetwork" ที่คลาสรับได้
 *
 * <p>seed คงที่ → ล้มเมื่อไหร่รันซ้ำได้ผลเดิม (ข้อความบอกเลขท่อ) ส่วนตัวนับ coverage ท้ายเทสต์กันไม่ให้
 * ตัวสุ่มเสื่อมไปสร้างแต่ท่อง่าย ๆ โดยไม่มีใครรู้
 */
class PipeRouterEquivalenceTest {

    private static final long SEED = 0x50_49_50_45L; // "PIPE"

    /** ท่อสุ่มบนโลก Proxy (เร็ว) / บน GridWorld (mock เดียวกับเทสต์อื่น แต่ช้า จึงรันน้อยกว่า) / ท่อประกอบมือ */
    private static final int DISCOVERED_NETWORKS = 1200;
    private static final int GRID_WORLD_NETWORKS = 60;
    private static final int HAND_BUILT_NETWORKS = 600;

    private static final BlockFace[] SIX = {
            BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST, BlockFace.UP, BlockFace.DOWN
    };
    private static final BlockFace[] HORIZONTAL = {
            BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST
    };
    private static final Material[] GLASS_TYPES = {
            Material.GLASS, Material.LIME_STAINED_GLASS, Material.TINTED_GLASS, Material.RED_STAINED_GLASS
    };
    /** ชนิดไอเทมของ frame/ไอเทมที่ส่ง — 4 ชนิด x 2 "NBT" ให้ TYPE กับ SIMILAR ตัดสินต่างกันได้ */
    private static final Material[] ITEM_TYPES = {
            Material.DIAMOND, Material.IRON_INGOT, Material.GOLD_INGOT, Material.COBBLESTONE
    };
    private static final double[] GLASS_GATE_DENSITY = {0.0, 0.05, 0.15, 0.4, 0.8};
    /** hashCode คงที่ของโลก Proxy → ลำดับใน HashSet (และเลข index ของกระจก) ซ้ำเดิมทุกครั้งที่รัน */
    private static final int WORLD_HASH = 0x5EED;

    private final List<ItemStack> palette = new ArrayList<>();
    private final ItemStack stranger = new TestItem(Material.DIRT, 0); // ไม่อยู่ใน frame ไหนเลย

    private final Map<MatchMode, PipeRouter> routers = new HashMap<>();
    private final Map<MatchMode, LegacyPipeRouter> legacy = new HashMap<>();
    private final NetworkDiscovery discovery;

    PipeRouterEquivalenceTest() {
        for (Material t : ITEM_TYPES) {
            for (int variant = 0; variant < 2; variant++) {
                palette.add(new TestItem(t, variant));
            }
        }
        for (MatchMode mode : MatchMode.values()) {
            routers.put(mode, new PipeRouter(mode));
            legacy.put(mode, new LegacyPipeRouter(mode));
        }
        // ต่อท่อด้วย NetworkDiscovery ตัวจริง: กล่อง = CHEST/BARREL, ความยาวไม่จำกัดในทางปฏิบัติ
        PipeConfig cfg = mock(PipeConfig.class, withSettings().stubOnly());
        when(cfg.maxPipeLength()).thenReturn(10_000);
        ContainerAccess containers = mock(ContainerAccess.class, withSettings().stubOnly());
        when(containers.isUsable(any(Block.class))).thenAnswer(inv -> {
            Material m = ((Block) inv.getArgument(0)).getType();
            return m == Material.CHEST || m == Material.BARREL;
        });
        discovery = new NetworkDiscovery(cfg, containers);
    }

    // ------------------------------------------------------------------
    // เทสต์
    // ------------------------------------------------------------------

    @Test
    void sameRoutesAsLegacyRouterOnRandomDiscoveredNetworks() {
        Random rnd = new Random(SEED);
        Coverage cov = new Coverage();
        FrameIndex previousFrames = null;
        for (int k = 0; k < DISCOVERED_NETWORKS; k++) {
            BlockFace facing = SIX[k % SIX.length];
            Layout layout = Layout.random(rnd, facing, rnd.nextInt(8) == 0 ? 200 : 60);
            ProxyWorld world = new ProxyWorld(layout);
            PipeNetwork net = discovery.discover(world.block(layout.ox, layout.oy, layout.oz)).network();
            if (net == null) {
                cov.skipped++;
                continue;
            }
            cov.network(net, facing);
            previousFrames = compareOn(net, world.world, sortedGlass(net), rnd, 4, 4,
                    "discovered #" + k, cov, previousFrames);
        }
        cov.assertDiscoveredCoverage();
        System.out.println("[PipeRouterEquivalenceTest] discovered (Proxy world): " + cov);
    }

    @Test
    void sameRoutesAsLegacyRouterOnRandomGridWorldNetworks() {
        // ชุดเล็กบน GridWorld (Mockito) — โลกจำลองตัวเดียวกับ PipeRouterTest/NetworkDiscoveryTest
        // ยืนยันว่าผลไม่ได้ขึ้นกับรายละเอียดของโลก Proxy
        Random rnd = new Random(SEED + 1);
        Coverage cov = new Coverage();
        for (int k = 0; k < GRID_WORLD_NETWORKS; k++) {
            BlockFace facing = SIX[k % SIX.length];
            Layout layout = Layout.random(rnd, facing, 30);
            GridWorld grid = layout.bakeInto(new GridWorld());
            PipeNetwork net = discovery.discover(grid.block(layout.ox, layout.oy, layout.oz)).network();
            if (net == null) {
                cov.skipped++;
                continue;
            }
            cov.network(net, facing);
            compareOn(net, grid.world, sortedGlass(net), rnd, 3, 2, "grid #" + k, cov, null);
        }
        assertTrue(cov.networks >= GRID_WORLD_NETWORKS / 2, "ได้ท่อจริงน้อยผิดปกติ: " + cov);
        assertTrue(cov.nonEmptyRoutes > 0 && cov.gateMattered > 0, "ไม่มีเคสที่มีความหมาย: " + cov);
        System.out.println("[PipeRouterEquivalenceTest] discovered (GridWorld): " + cov);
    }

    @Test
    void sameRoutesAsLegacyRouterOnHandBuiltNetworks() {
        // ท่อที่ discover ไม่มีวันสร้าง แต่ PipeNetwork รับได้: output ที่ equals กันแต่เป็นคนละ object,
        // output ตัวเดิมซ้ำในลิสต์เดียว, piston คนละตัวที่ตำแหน่งเดียวกัน, output ที่แขวนใต้กระจกที่มันไม่ได้ติด,
        // key ของ outputsByGlass ที่ไม่ใช่กระจกของท่อ, กระจกที่ไม่มีวันเดินถึง (คนละโลก / พิกัดทศนิยม / มี yaw)
        Random rnd = new Random(SEED + 2);
        Coverage cov = new Coverage();
        for (int k = 0; k < HAND_BUILT_NETWORKS; k++) {
            BlockFace facing = SIX[k % SIX.length];
            HandBuilt hb = HandBuilt.random(rnd, facing);
            cov.network(hb.net, facing);
            compareOn(hb.net, hb.world.world, hb.glassInOrder, rnd, 3, 3, "hand-built #" + k, cov, null);
        }
        assertTrue(cov.nonEmptyRoutes > 0 && cov.multiOutputRoutes > 0 && cov.gateMattered > 0,
                "ไม่มีเคสที่มีความหมาย: " + cov);
        System.out.println("[PipeRouterEquivalenceTest] hand-built: " + cov);
    }

    // ------------------------------------------------------------------
    // การเทียบ
    // ------------------------------------------------------------------

    /**
     * route ด้วยทั้งสองตัวแล้วเทียบ: ชุด frame แรกว่างเสมอ (ใช้เป็นฐานดูว่า gate มีผลไหม) ชุดถัดไปสุ่ม
     * FrameIndex ตัวเดียวถูกใช้กับหลายไอเทม (แบบเดียวกับ extract ใน pulse เดียว) และสลับข้ามท่อเป็นบางครั้ง
     * (แคช gate ที่ resolve แล้วต้องไม่ติดค้างข้าม graph) — คืน FrameIndex ตัวสุดท้ายไว้ใช้สลับรอบหน้า
     */
    private FrameIndex compareOn(PipeNetwork net, World world, List<Location> glassInOrder, Random rnd,
                                 int frameSets, int itemsPerSet, String where, Coverage cov,
                                 FrameIndex foreignFrames) {
        int ungated = -1; // ไม่มี frame = ทุกไอเทมได้เส้นทางเดียวกัน จึงใช้เป็นฐานดูว่า gate ตัดอะไรทิ้งไปไหม
        FrameIndex frames = null;
        for (int set = 0; set < frameSets; set++) {
            frames = set == 0 ? FrameIndex.empty() : FrameIndex.forTesting(randomGates(net, world, glassInOrder, rnd));
            for (int i = 0; i < itemsPerSet; i++) {
                ItemStack item = rnd.nextInt(9) == 0 ? stranger : palette.get(rnd.nextInt(palette.size()));
                for (MatchMode mode : MatchMode.values()) {
                    List<PipeOutput> expected = legacy.get(mode).route(net, item, frames);
                    List<PipeOutput> actual = routers.get(mode).route(net, item, frames);
                    int frameSet = set;
                    assertSameRoute(expected, actual, () -> where + " frames#" + frameSet + " " + item + " " + mode);
                    cov.route(expected);
                    if (set == 0) {
                        ungated = expected.size();
                    } else if (expected.size() < ungated) {
                        cov.gateMattered++;
                    }
                }
            }
        }
        if (foreignFrames != null) {
            // FrameIndex ของท่ออื่น: ใช้กับท่อนี้แล้วกลับไปใช้กับท่อเดิม ผลต้องยังตรงกันทั้งสองทาง
            ItemStack item = palette.get(rnd.nextInt(palette.size()));
            for (MatchMode mode : MatchMode.values()) {
                assertSameRoute(legacy.get(mode).route(net, item, foreignFrames),
                        routers.get(mode).route(net, item, foreignFrames), () -> where + " foreign frames " + mode);
                assertSameRoute(legacy.get(mode).route(net, item, frames),
                        routers.get(mode).route(net, item, frames), () -> where + " back to own frames " + mode);
            }
        }
        return frames;
    }

    /** frame สุ่ม: key เป็น Location ใหม่ทุกตัว (แบบที่ scanChunk สร้าง) ไม่ใช่ instance เดียวกับในท่อ */
    private Map<Location, List<ItemStack>> randomGates(PipeNetwork net, World world,
                                                       List<Location> glassInOrder, Random rnd) {
        Map<Location, List<ItemStack>> gates = new HashMap<>();
        double glassDensity = GLASS_GATE_DENSITY[rnd.nextInt(GLASS_GATE_DENSITY.length)];
        if (rnd.nextInt(4) == 0) {
            gates.put(fresh(world, net.inputPiston()), randomFilters(rnd));
        }
        for (Location g : glassInOrder) {
            if (rnd.nextDouble() < glassDensity) {
                gates.put(fresh(world, g), randomFilters(rnd));
            }
        }
        for (PipeOutput out : net.outputs()) {
            if (rnd.nextInt(3) == 0) {
                gates.put(fresh(world, out.piston()), randomFilters(rnd));
            }
            if (rnd.nextInt(8) == 0) {
                gates.put(fresh(world, out.destContainer()), randomFilters(rnd)); // ไม่ใช่ gate -> ต้องไม่มีผล
            }
        }
        if (rnd.nextInt(4) == 0) {
            gates.put(fresh(world, net.sourceContainer()), randomFilters(rnd)); // ไม่ใช่ gate -> ต้องไม่มีผล
        }
        return gates;
    }

    private List<ItemStack> randomFilters(Random rnd) {
        List<ItemStack> filters = new ArrayList<>();
        if (rnd.nextInt(20) == 0) {
            return filters; // list ว่าง = เหมือนไม่มี frame
        }
        int n = 1 + rnd.nextInt(3);
        for (int i = 0; i < n; i++) {
            filters.add(palette.get(rnd.nextInt(palette.size())));
        }
        return filters;
    }

    private static Location fresh(World world, Location l) {
        return new Location(world, l.getBlockX(), l.getBlockY(), l.getBlockZ());
    }

    /** กระจกของท่อเรียงตามพิกัด — ให้การสุ่ม frame ไม่ขึ้นกับลำดับใน HashSet (GridWorld ใช้ hashCode ของ mock) */
    private static List<Location> sortedGlass(PipeNetwork net) {
        List<Location> glass = new ArrayList<>(net.pipeBlocks());
        glass.sort(Comparator.comparingInt(Location::getBlockX)
                .thenComparingInt(Location::getBlockY)
                .thenComparingInt(Location::getBlockZ));
        return glass;
    }

    /** ต้องเป็น output ตัวเดียวกัน (instance เดียวกัน) ลำดับเดียวกันทุกช่อง — ไม่ใช่แค่ equals */
    private static void assertSameRoute(List<PipeOutput> expected, List<PipeOutput> actual, Supplier<String> where) {
        boolean same = expected.size() == actual.size();
        for (int i = 0; same && i < expected.size(); i++) {
            same = expected.get(i) == actual.get(i);
        }
        if (!same) {
            fail(where.get() + ": legacy " + describe(expected) + " แต่ router ใหม่ได้ " + describe(actual));
        }
    }

    private static String describe(List<PipeOutput> route) {
        List<String> parts = new ArrayList<>();
        for (PipeOutput out : route) {
            Location p = out.piston();
            parts.add(p.getBlockX() + "," + p.getBlockY() + "," + p.getBlockZ() + "@" + System.identityHashCode(out));
        }
        return parts.toString();
    }

    // ------------------------------------------------------------------
    // ตัวนับ coverage
    // ------------------------------------------------------------------

    private static final class Coverage {
        int networks;
        int skipped;
        final int[] perFacing = new int[SIX.length];
        int withLoop;
        int withBranch;
        int withVertical;
        int withOutputOnTwoGlass;
        int withOutputOnThreeGlass;
        int withSeveralOutputsOnOneGlass;
        int withSeveralStartGlass;
        int largest;
        int routes;
        int nonEmptyRoutes;
        int multiOutputRoutes;
        int gateMattered;

        void network(PipeNetwork net, BlockFace facing) {
            networks++;
            for (int f = 0; f < SIX.length; f++) {
                if (SIX[f] == facing) {
                    perFacing[f]++;
                }
            }
            Set<Location> glass = net.pipeBlocks();
            largest = Math.max(largest, glass.size());
            World world = net.inputPiston().getWorld();
            int edges = 0;
            boolean branch = false;
            boolean vertical = false;
            boolean severalOnOne = false;
            Map<PipeOutput, Integer> hangs = new HashMap<>();
            for (Location g : glass) {
                int around = 0;
                for (BlockFace f : SIX) {
                    if (glass.contains(relative(world, g, f))) {
                        around++;
                        vertical |= f == BlockFace.UP;
                    }
                }
                edges += around;
                branch |= around >= 3;
                List<PipeOutput> here = net.outputsAtGlass(g);
                severalOnOne |= here.size() >= 2;
                for (PipeOutput out : here) {
                    hangs.merge(out, 1, Integer::sum);
                }
            }
            int start = 0;
            for (BlockFace f : SIX) {
                if (glass.contains(relative(world, net.inputPiston(), f))) {
                    start++;
                }
            }
            withLoop += edges / 2 >= glass.size() ? 1 : 0; // ต่อกันเป็นก้อนเดียว: เส้นเชื่อม >= จำนวนก้อน = มีวง
            withBranch += branch ? 1 : 0;
            withVertical += vertical ? 1 : 0;
            withSeveralOutputsOnOneGlass += severalOnOne ? 1 : 0;
            withSeveralStartGlass += start >= 2 ? 1 : 0;
            int maxHang = hangs.values().stream().max(Integer::compare).orElse(0);
            withOutputOnTwoGlass += maxHang >= 2 ? 1 : 0;
            withOutputOnThreeGlass += maxHang >= 3 ? 1 : 0;
        }

        void route(List<PipeOutput> expected) {
            routes++;
            nonEmptyRoutes += expected.isEmpty() ? 0 : 1;
            multiOutputRoutes += expected.size() >= 2 ? 1 : 0;
        }

        void assertDiscoveredCoverage() {
            assertTrue(networks >= DISCOVERED_NETWORKS * 3 / 4, "ได้ท่อจริงน้อยผิดปกติ: " + this);
            for (int f = 0; f < SIX.length; f++) {
                assertTrue(perFacing[f] >= 50, "input หัน " + SIX[f] + " น้อยเกินไป: " + this);
            }
            assertTrue(withLoop >= 50, "ท่อที่วนเป็นวงน้อยเกินไป: " + this);
            assertTrue(withBranch >= 100, "ท่อที่แตกกิ่งน้อยเกินไป: " + this);
            assertTrue(withVertical >= 100, "ท่อแนวดิ่งน้อยเกินไป: " + this);
            assertTrue(withOutputOnTwoGlass >= 100, "piston ที่ติดกระจก 2 ก้อนน้อยเกินไป: " + this);
            assertTrue(withOutputOnThreeGlass >= 10, "piston ที่ติดกระจก 3 ก้อนน้อยเกินไป: " + this);
            assertTrue(withSeveralOutputsOnOneGlass >= 100, "output หลายตัวบนกระจกก้อนเดียวน้อยเกินไป: " + this);
            assertTrue(withSeveralStartGlass >= 100, "input ที่ติดกระจกหลายก้อนน้อยเกินไป: " + this);
            assertTrue(largest >= 150, "ไม่มีท่อใหญ่เลย: " + this);
            assertTrue(nonEmptyRoutes >= routes / 4, "route ที่ไปถึง output น้อยเกินไป: " + this);
            assertTrue(multiOutputRoutes >= routes / 10, "route ที่ได้หลาย output น้อยเกินไป: " + this);
            assertTrue(gateMattered >= routes / 20, "frame แทบไม่มีผลเลย: " + this);
        }

        @Override
        public String toString() {
            return "networks=" + networks + " skipped=" + skipped + " routes=" + routes
                    + " nonEmpty=" + nonEmptyRoutes + " multiOutput=" + multiOutputRoutes
                    + " gateMattered=" + gateMattered + " perFacing=" + Arrays.toString(perFacing)
                    + " loop=" + withLoop + " branch=" + withBranch + " vertical=" + withVertical
                    + " outputOn2Glass=" + withOutputOnTwoGlass + " outputOn3Glass=" + withOutputOnThreeGlass
                    + " severalOutputsOnOneGlass=" + withSeveralOutputsOnOneGlass
                    + " severalStartGlass=" + withSeveralStartGlass + " largest=" + largest;
        }
    }

    // ------------------------------------------------------------------
    // ผังท่อสุ่ม (ป้อนให้ NetworkDiscovery)
    // ------------------------------------------------------------------

    /** ผังบล็อกของท่อสุ่มหนึ่งเส้น — ช่องที่ไม่ได้ตั้ง = อากาศ */
    private static final class Layout {
        final Map<Long, Material> types = new LinkedHashMap<>();
        final Map<Long, BlockFace> facings = new LinkedHashMap<>();
        final List<int[]> glass = new ArrayList<>();
        int ox;
        int oy;
        int oz;
        int radius;
        Material glassType;

        Material type(int x, int y, int z) {
            return types.get(key(x, y, z));
        }

        BlockFace facing(int x, int y, int z) {
            return facings.get(key(x, y, z));
        }

        void set(int x, int y, int z, Material m) {
            types.put(key(x, y, z), m);
        }

        void piston(int x, int y, int z, Material m, BlockFace f) {
            set(x, y, z, m);
            facings.put(key(x, y, z), f);
        }

        boolean inBounds(int x, int y, int z) {
            return Math.abs(x - ox) <= radius && Math.abs(y - oy) <= radius && Math.abs(z - oz) <= radius;
        }

        /** วางกระจกถ้าช่องว่างและอยู่ในขอบเขต */
        void addGlass(int x, int y, int z) {
            if (inBounds(x, y, z) && type(x, y, z) == null) {
                set(x, y, z, glassType);
                glass.add(new int[]{x, y, z});
            }
        }

        int glassAround(int x, int y, int z) {
            int n = 0;
            for (BlockFace f : SIX) {
                if (type(x + f.getModX(), y + f.getModY(), z + f.getModZ()) == glassType) {
                    n++;
                }
            }
            return n;
        }

        /**
         * input = sticky piston หัน facing เข้ากล่อง, กระจกโตเป็นท่อนตรงจากก้อนที่มีอยู่ (ท่อนที่ชนกระจกเดิม
         * ทะลุผ่าน = เกิดวง, บางทีเติมเป็นแผ่น 2x2 = ทางแยกถี่ ๆ) แล้วโรย output หลายรูปแบบ
         */
        static Layout random(Random rnd, BlockFace facing, int maxGlass) {
            Layout l = new Layout();
            l.ox = rnd.nextInt(4001) - 2000;
            l.oy = rnd.nextInt(361) - 60;
            l.oz = rnd.nextInt(4001) - 2000;
            l.radius = 2 + rnd.nextInt(6);
            l.glassType = GLASS_TYPES[rnd.nextInt(GLASS_TYPES.length)];
            l.piston(l.ox, l.oy, l.oz, Material.STICKY_PISTON, facing);
            l.set(l.ox + facing.getModX(), l.oy + facing.getModY(), l.oz + facing.getModZ(),
                    rnd.nextBoolean() ? Material.CHEST : Material.BARREL);

            List<BlockFace> around = new ArrayList<>(List.of(SIX));
            around.remove(facing);
            Collections.shuffle(around, rnd);
            int seeds = 1 + rnd.nextInt(3);
            for (int i = 0; i < seeds; i++) {
                BlockFace f = around.get(i);
                l.addGlass(l.ox + f.getModX(), l.oy + f.getModY(), l.oz + f.getModZ());
            }

            int target = 1 + rnd.nextInt(maxGlass);
            for (int attempt = 0; l.glass.size() < target && attempt < target * 30; attempt++) {
                int[] from = l.glass.get(rnd.nextInt(l.glass.size()));
                BlockFace d = rnd.nextInt(10) < 3
                        ? (rnd.nextBoolean() ? BlockFace.UP : BlockFace.DOWN)
                        : HORIZONTAL[rnd.nextInt(HORIZONTAL.length)];
                int len = 1 + rnd.nextInt(5);
                for (int s = 1; s <= len; s++) {
                    int x = from[0] + d.getModX() * s;
                    int y = from[1] + d.getModY() * s;
                    int z = from[2] + d.getModZ() * s;
                    if (!l.inBounds(x, y, z)) {
                        break;
                    }
                    Material m = l.type(x, y, z);
                    if (m == l.glassType) {
                        continue;
                    }
                    if (m != null) {
                        break; // ชนกล่อง/piston
                    }
                    l.addGlass(x, y, z);
                }
                if (rnd.nextInt(12) == 0) {
                    l.blob(from, rnd);
                }
            }

            int outputs = 1 + rnd.nextInt(8);
            for (int i = 0; i < outputs; i++) {
                int kind = rnd.nextInt(10);
                if (kind < 3) {
                    int[] g = l.glass.get(rnd.nextInt(l.glass.size()));
                    BlockFace f = SIX[rnd.nextInt(SIX.length)];
                    l.output(g[0] + f.getModX(), g[1] + f.getModY(), g[2] + f.getModZ(), rnd);
                } else if (kind < 6) {
                    // ช่องที่ติดกระจก >= 2 ก้อน (มุมใน / ร่องระหว่างกิ่ง) -> piston ตัวเดียวถูกแขวนใต้หลายก้อน
                    List<int[]> cells = l.emptyCellsTouchingGlass(2);
                    if (!cells.isEmpty()) {
                        int[] c = cells.get(rnd.nextInt(cells.size()));
                        l.output(c[0], c[1], c[2], rnd);
                    }
                } else if (kind < 8) {
                    // output หลายตัวบนกระจกก้อนเดียว
                    int[] g = l.glass.get(rnd.nextInt(l.glass.size()));
                    List<BlockFace> faces = new ArrayList<>(List.of(SIX));
                    Collections.shuffle(faces, rnd);
                    int wanted = 2 + rnd.nextInt(2);
                    for (BlockFace f : faces) {
                        if (wanted == 0) {
                            break;
                        }
                        if (l.output(g[0] + f.getModX(), g[1] + f.getModY(), g[2] + f.getModZ(), rnd)) {
                            wanted--;
                        }
                    }
                } else {
                    int[] g = l.glass.get(rnd.nextInt(l.glass.size()));
                    BlockFace f = SIX[rnd.nextInt(SIX.length)];
                    l.dudPiston(g[0] + f.getModX(), g[1] + f.getModY(), g[2] + f.getModZ(), rnd);
                }
            }
            return l;
        }

        /** แผ่นกระจก 2x2 บนระนาบสุ่มที่มุม from */
        void blob(int[] from, Random rnd) {
            BlockFace a = SIX[rnd.nextInt(SIX.length)];
            BlockFace b;
            do {
                b = SIX[rnd.nextInt(SIX.length)];
            } while (b == a || b == a.getOppositeFace());
            for (int i = 0; i <= 1; i++) {
                for (int j = 0; j <= 1; j++) {
                    addGlass(from[0] + a.getModX() * i + b.getModX() * j,
                            from[1] + a.getModY() * i + b.getModY() * j,
                            from[2] + a.getModZ() * i + b.getModZ() * j);
                }
            }
        }

        List<int[]> emptyCellsTouchingGlass(int minGlass) {
            List<int[]> cells = new ArrayList<>();
            Set<Long> seen = new HashSet<>();
            for (int[] g : glass) {
                for (BlockFace f : SIX) {
                    int x = g[0] + f.getModX();
                    int y = g[1] + f.getModY();
                    int z = g[2] + f.getModZ();
                    if (type(x, y, z) == null && seen.add(key(x, y, z)) && glassAround(x, y, z) >= minGlass) {
                        cells.add(new int[]{x, y, z});
                    }
                }
            }
            return cells;
        }

        /** output piston ที่ช่องว่าง (x,y,z) หันเข้ากล่อง (วางกล่องใหม่ หรือใช้กล่องที่อยู่ติดกันอยู่แล้ว) */
        boolean output(int x, int y, int z, Random rnd) {
            if (type(x, y, z) != null) {
                return false;
            }
            List<BlockFace> ok = new ArrayList<>();
            for (BlockFace f : SIX) {
                Material t = type(x + f.getModX(), y + f.getModY(), z + f.getModZ());
                if (t == null || t == Material.CHEST || t == Material.BARREL) {
                    ok.add(f);
                }
            }
            if (ok.isEmpty()) {
                return false;
            }
            BlockFace f = ok.get(rnd.nextInt(ok.size()));
            int dx = x + f.getModX();
            int dy = y + f.getModY();
            int dz = z + f.getModZ();
            if (type(dx, dy, dz) == null) {
                set(dx, dy, dz, rnd.nextInt(4) == 0 ? Material.BARREL : Material.CHEST);
            }
            piston(x, y, z, Material.PISTON, f);
            return true;
        }

        /** piston ที่หันเข้ากระจก/อากาศ (ไม่ใช่กล่อง) — discover ต้องไม่นับเป็น output */
        void dudPiston(int x, int y, int z, Random rnd) {
            if (type(x, y, z) != null) {
                return;
            }
            List<BlockFace> ok = new ArrayList<>();
            for (BlockFace f : SIX) {
                Material t = type(x + f.getModX(), y + f.getModY(), z + f.getModZ());
                if (t == null || t == glassType) {
                    ok.add(f);
                }
            }
            if (!ok.isEmpty()) {
                piston(x, y, z, Material.PISTON, ok.get(rnd.nextInt(ok.size())));
            }
        }

        /** ใส่ผังลง GridWorld: ชนิดบล็อก + ทิศ piston (ช่องรอบ sticky piston ที่ว่างต้องเป็น AIR ให้ discover อ่านได้) */
        GridWorld bakeInto(GridWorld w) {
            for (Map.Entry<Long, Material> e : types.entrySet()) {
                int[] c = unkey(e.getKey());
                when(w.block(c[0], c[1], c[2]).getType()).thenReturn(e.getValue());
            }
            for (Map.Entry<Long, BlockFace> e : facings.entrySet()) {
                int[] c = unkey(e.getKey());
                w.setFacing(c[0], c[1], c[2], e.getValue());
            }
            for (BlockFace f : SIX) {
                int x = ox + f.getModX();
                int y = oy + f.getModY();
                int z = oz + f.getModZ();
                if (type(x, y, z) == null) {
                    when(w.block(x, y, z).getType()).thenReturn(Material.AIR);
                }
            }
            return w;
        }
    }

    private static long key(int x, int y, int z) {
        return ((long) (x & 0x1FFFFF) << 42) | ((long) (y & 0x1FFFFF) << 21) | (z & 0x1FFFFF);
    }

    private static int[] unkey(long k) {
        return new int[]{signed21(k >>> 42), signed21(k >>> 21), signed21(k)};
    }

    private static int signed21(long bits) {
        int v = (int) (bits & 0x1FFFFF);
        return (v & 0x100000) != 0 ? v - 0x200000 : v;
    }

    private static Location relative(World world, Location l, BlockFace f) {
        return new Location(world, l.getBlockX() + f.getModX(), l.getBlockY() + f.getModY(), l.getBlockZ() + f.getModZ());
    }

    // ------------------------------------------------------------------
    // ท่อประกอบมือ (รูปทรงที่ discover ไม่มีวันสร้าง)
    // ------------------------------------------------------------------

    private static final class HandBuilt {
        ProxyWorld world;
        PipeNetwork net;
        final List<Location> glassInOrder = new ArrayList<>();

        static HandBuilt random(Random rnd, BlockFace facing) {
            HandBuilt hb = new HandBuilt();
            Layout layout = new Layout();
            layout.ox = rnd.nextInt(2001) - 1000;
            layout.oy = rnd.nextInt(200);
            layout.oz = rnd.nextInt(2001) - 1000;
            layout.piston(layout.ox, layout.oy, layout.oz, Material.STICKY_PISTON, facing);
            hb.world = new ProxyWorld(layout);
            World w = hb.world.world;
            Location input = new Location(w, layout.ox, layout.oy, layout.oz);
            Location source = relative(w, input, facing);

            // กระจก: เดินสุ่มจากข้าง input (ไม่ทับ input/ต้นทาง) — ทับรอยเดิมได้ = วง
            Set<Location> glass = new HashSet<>();
            BlockFace first;
            do {
                first = SIX[rnd.nextInt(SIX.length)];
            } while (first == facing);
            Location cur = relative(w, input, first);
            int steps = 1 + rnd.nextInt(40);
            BlockFace dir = first;
            for (int s = 0; s < steps; s++) {
                if (!cur.equals(input) && !cur.equals(source) && glass.add(cur)) {
                    hb.glassInOrder.add(cur);
                }
                if (rnd.nextInt(3) == 0) {
                    dir = SIX[rnd.nextInt(SIX.length)];
                }
                cur = relative(w, cur, dir);
            }
            if (hb.glassInOrder.isEmpty()) {
                Location only = relative(w, input, first);
                glass.add(only);
                hb.glassInOrder.add(only);
            }
            // กระจกที่ไม่มีวันเดินถึง: คนละโลก / พิกัดทศนิยม / มี yaw (Location#equals ไม่ตรงกับ block location)
            Location any = hb.glassInOrder.get(rnd.nextInt(hb.glassInOrder.size()));
            if (rnd.nextInt(4) == 0) {
                glass.add(new Location(new ProxyWorld(new Layout()).world,
                        any.getBlockX() + 1, any.getBlockY(), any.getBlockZ()));
            }
            if (rnd.nextInt(4) == 0) {
                glass.add(new Location(w, any.getBlockX() + 0.5, any.getBlockY() + 1, any.getBlockZ()));
            }
            if (rnd.nextInt(4) == 0) {
                glass.add(new Location(w, any.getBlockX(), any.getBlockY() - 1, any.getBlockZ(), 90f, 0f));
            }

            List<PipeOutput> outputs = new ArrayList<>();
            Map<Location, List<PipeOutput>> byGlass = new HashMap<>();
            int count = 1 + rnd.nextInt(7);
            for (int i = 0; i < count; i++) {
                Location g = hb.glassInOrder.get(rnd.nextInt(hb.glassInOrder.size()));
                Location piston = relative(w, g, SIX[rnd.nextInt(SIX.length)]);
                if (rnd.nextInt(8) == 0) {
                    piston = relative(w, piston, SIX[rnd.nextInt(SIX.length)]); // มักไม่ติดกระจกที่แขวน
                }
                Location dest = relative(w, piston, SIX[rnd.nextInt(SIX.length)]);
                Location glassField = rnd.nextBoolean() ? g : hb.glassInOrder.get(rnd.nextInt(hb.glassInOrder.size()));
                Material destType = rnd.nextBoolean() ? Material.CHEST : Material.BARREL;
                PipeOutput out = new PipeOutput(glassField, piston, dest, destType);
                outputs.add(out);
                hang(byGlass, keyOf(g, rnd), out);
                for (BlockFace f : SIX) {
                    Location other = relative(w, piston, f);
                    if (!other.equals(g) && glass.contains(other) && rnd.nextInt(10) < 7) {
                        hang(byGlass, keyOf(other, rnd), out); // แขวนใต้ทุกก้อนที่ติดแบบ discover
                    }
                }
                if (rnd.nextInt(5) == 0) {
                    hang(byGlass, keyOf(hb.glassInOrder.get(rnd.nextInt(hb.glassInOrder.size())), rnd), out);
                }
                if (rnd.nextInt(6) == 0) {
                    hang(byGlass, keyOf(g, rnd), out); // object เดิมซ้ำในลิสต์เดียว
                }
                if (rnd.nextInt(4) == 0) {
                    // คนละ object แต่ equals กัน -> ต้องถูกกันซ้ำเหมือน List#contains
                    PipeOutput twin = new PipeOutput(glassField, piston.clone(), dest.clone(), destType);
                    hang(byGlass, keyOf(rnd.nextBoolean() ? g : hb.glassInOrder.get(
                            rnd.nextInt(hb.glassInOrder.size())), rnd), twin);
                    if (rnd.nextBoolean()) {
                        outputs.add(twin);
                    }
                }
                if (rnd.nextInt(5) == 0) {
                    // piston ตำแหน่งเดียวกันแต่ปลายทางคนละชนิด = คนละ output (ไม่ equals) ต้องได้ทั้งคู่
                    PipeOutput sibling = new PipeOutput(glassField, piston, dest,
                            destType == Material.CHEST ? Material.BARREL : Material.CHEST);
                    outputs.add(sibling);
                    hang(byGlass, keyOf(g, rnd), sibling);
                }
                if (rnd.nextInt(8) == 0) {
                    hang(byGlass, relative(w, piston, BlockFace.UP), out); // key ที่ไม่ใช่กระจกของท่อ
                }
            }
            hb.net = new PipeNetwork(input, source, Material.GLASS, glass, outputs, byGlass);
            return hb;
        }

        /** key ของ outputsByGlass: instance เดียวกับในท่อ หรือ Location ใหม่ที่ equals กัน */
        private static Location keyOf(Location glass, Random rnd) {
            return rnd.nextBoolean() ? glass : glass.clone();
        }

        private static void hang(Map<Location, List<PipeOutput>> byGlass, Location key, PipeOutput out) {
            byGlass.computeIfAbsent(key, k -> new ArrayList<>()).add(out);
        }
    }

    // ------------------------------------------------------------------
    // โลก Proxy + ไอเทมทดสอบ
    // ------------------------------------------------------------------

    /**
     * โลกจำลองแบบเบาด้วย {@link Proxy} — GridWorld ผ่าน Mockito ทุกการเรียก จึงช้าเกินกว่าจะรัน router รุ่นเดิม
     * หลายหมื่นรอบ พฤติกรรมเลียน CraftBukkit: {@code getLocation()} คืน Location ใหม่ทุกครั้ง, {@code getRelative}
     * = บล็อกที่พิกัดติดกัน, ช่องที่ไม่ได้ตั้ง = AIR; เรียกเมธอดอื่นนอกจากนี้ = โยน (จะได้รู้ถ้ามีใครแตะโลกเกินคาด)
     */
    static final class ProxyWorld {
        final World world;
        private final Layout layout;
        private final Map<Long, Block> blocks = new HashMap<>();

        private ProxyWorld(Layout layout) {
            this.layout = layout;
            this.world = (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class},
                    (self, m, args) -> {
                        switch (m.getName()) {
                            case "getBlockAt":
                                if (args.length == 1) {
                                    Location l = (Location) args[0];
                                    return block(l.getBlockX(), l.getBlockY(), l.getBlockZ());
                                }
                                return block((Integer) args[0], (Integer) args[1], (Integer) args[2]);
                            case "equals":
                                return self == args[0];
                            case "hashCode":
                                return WORLD_HASH;
                            case "toString":
                                return "ProxyWorld";
                            default:
                                throw new UnsupportedOperationException("World." + m.getName());
                        }
                    });
        }

        Block block(int x, int y, int z) {
            return blocks.computeIfAbsent(key(x, y, z), k -> newBlock(x, y, z));
        }

        private Block newBlock(int x, int y, int z) {
            return (Block) Proxy.newProxyInstance(Block.class.getClassLoader(), new Class<?>[]{Block.class},
                    (self, m, args) -> {
                        switch (m.getName()) {
                            case "getRelative":
                                if (args.length == 1 && args[0] instanceof BlockFace f) {
                                    return block(x + f.getModX(), y + f.getModY(), z + f.getModZ());
                                }
                                throw new UnsupportedOperationException("Block.getRelative" + Arrays.toString(args));
                            case "getLocation":
                                if (args == null) {
                                    return new Location(world, x, y, z);
                                }
                                throw new UnsupportedOperationException("Block.getLocation(Location)");
                            case "getType": {
                                Material t = layout.type(x, y, z);
                                return t == null ? Material.AIR : t;
                            }
                            case "getBlockData": {
                                BlockFace f = layout.facing(x, y, z);
                                return f == null ? null : directional(f);
                            }
                            case "getWorld":
                                return world;
                            case "getX":
                                return x;
                            case "getY":
                                return y;
                            case "getZ":
                                return z;
                            case "equals":
                                return self == args[0];
                            case "hashCode":
                                return (x * 31 + y) * 31 + z;
                            case "toString":
                                return "Block[" + x + "," + y + "," + z + "]";
                            default:
                                throw new UnsupportedOperationException("Block." + m.getName());
                        }
                    });
        }

        private static Directional directional(BlockFace facing) {
            return (Directional) Proxy.newProxyInstance(Directional.class.getClassLoader(),
                    new Class<?>[]{Directional.class}, (self, m, args) -> {
                        switch (m.getName()) {
                            case "getFacing":
                                return facing;
                            case "equals":
                                return self == args[0];
                            case "hashCode":
                                return facing.hashCode();
                            case "toString":
                                return "Directional[" + facing + "]";
                            default:
                                throw new UnsupportedOperationException("Directional." + m.getName());
                        }
                    });
        }
    }

    /**
     * ไอเทมที่ไม่ต้องมีเซิร์ฟเวอร์: TYPE เทียบ {@code getType()} ตามปกติ ส่วน SIMILAR (isSimilar) เทียบชนิด +
     * variant (แทน NBT) → ไอเทมชนิดเดียวกันคนละ variant ผ่าน frame โหมด TYPE แต่ไม่ผ่านโหมด SIMILAR
     */
    private static final class TestItem extends ItemStack {
        private final int variant;

        TestItem(Material type, int variant) {
            super(type);
            this.variant = variant;
        }

        @Override
        public boolean isSimilar(ItemStack other) {
            return other instanceof TestItem t && t.getType() == getType() && t.variant == variant;
        }

        @Override
        public String toString() {
            return getType() + "#" + variant;
        }
    }
}
