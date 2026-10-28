package com.peakkup.pipeplugin;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * เทสต์ตัวจำแนกกระจกท่อและการอ่านทิศ (pure/mock — ไม่ต้องรัน server)
 */
class NetworkDiscoveryTest {

    @Test
    void plainAndTintedGlassArePipeGlass() {
        assertTrue(NetworkDiscovery.isPipeGlass(Material.GLASS));
        assertTrue(NetworkDiscovery.isPipeGlass(Material.TINTED_GLASS));
    }

    @Test
    void allSixteenStainedGlassBlocksArePipeGlass() {
        int count = 0;
        for (Material m : Material.values()) {
            String name = m.name();
            if (name.startsWith("LEGACY_")) {
                continue; // ข้าม material เก่า (data-value) ที่ไม่มีวันปรากฏบนบล็อกจริงในเซิร์ฟเวอร์ 1.13+
            }
            if (name.endsWith("STAINED_GLASS") && !name.endsWith("PANE")) {
                assertTrue(NetworkDiscovery.isPipeGlass(m), m + " ควรเป็นกระจกท่อ");
                count++;
            }
        }
        assertEquals(16, count, "ต้องมี stained glass ครบ 16 สี");
    }

    @Test
    void glassPanesAreNotPipeGlass() {
        assertFalse(NetworkDiscovery.isPipeGlass(Material.GLASS_PANE));
        for (Material m : Material.values()) {
            if (m.name().endsWith("STAINED_GLASS_PANE")) {
                assertFalse(NetworkDiscovery.isPipeGlass(m), m + " (pane) ต้องไม่ใช่กระจกท่อ");
            }
        }
    }

    @Test
    void nonGlassMaterialsAreNotPipeGlass() {
        assertFalse(NetworkDiscovery.isPipeGlass(Material.STONE));
        assertFalse(NetworkDiscovery.isPipeGlass(Material.GLASS_BOTTLE));
        assertFalse(NetworkDiscovery.isPipeGlass(Material.CHEST));
        assertFalse(NetworkDiscovery.isPipeGlass(Material.PISTON));
        assertFalse(NetworkDiscovery.isPipeGlass(Material.AIR));
    }

    @Test
    void facingOfReadsDirectionalBlockData() {
        Directional dir = mock(Directional.class);
        when(dir.getFacing()).thenReturn(BlockFace.EAST);
        Block block = mock(Block.class);
        when(block.getBlockData()).thenReturn(dir);

        assertEquals(BlockFace.EAST, NetworkDiscovery.facingOf(block));
    }

    @Test
    void facingOfReturnsNullForNonDirectional() {
        BlockData plain = mock(BlockData.class);
        Block block = mock(Block.class);
        when(block.getBlockData()).thenReturn(plain);

        assertNull(NetworkDiscovery.facingOf(block));
    }

    // ------------------------------------------------------------------
    // discover() บนโลกจำลอง
    // ------------------------------------------------------------------

    /** กริดที่ตั้งชนิดบล็อกได้ ช่องที่ไม่ได้ตั้ง = AIR (ต้องเรียก bake ก่อน discover) */
    private static final class Layout {
        final GridWorld w = new GridWorld();
        private final Map<String, Material> types = new HashMap<>();

        void set(int x, int y, int z, Material m) {
            types.put(x + "," + y + "," + z, m);
        }

        void piston(int x, int y, int z, Material type, BlockFace facing) {
            set(x, y, z, type);
            w.setFacing(x, y, z, facing);
        }

        /** output piston ที่ (x,y,z) หันขึ้นเข้ากล่องข้างบน */
        void outputUp(int x, int y, int z) {
            piston(x, y, z, Material.PISTON, BlockFace.UP);
            set(x, y + 1, z, Material.CHEST);
        }

        void bake(int minX, int maxX, int minY, int maxY, int minZ, int maxZ) {
            for (int x = minX; x <= maxX; x++) {
                for (int y = minY; y <= maxY; y++) {
                    for (int z = minZ; z <= maxZ; z++) {
                        Material m = types.getOrDefault(x + "," + y + "," + z, Material.AIR);
                        when(w.block(x, y, z).getType()).thenReturn(m);
                    }
                }
            }
        }

        NetworkDiscovery.Result discover(int maxLength, int x, int y, int z) {
            PipeConfig cfg = mock(PipeConfig.class);
            when(cfg.maxPipeLength()).thenReturn(maxLength);
            ContainerAccess containers = mock(ContainerAccess.class);
            when(containers.isUsable(any(Block.class))).thenAnswer(inv ->
                    ((Block) inv.getArgument(0)).getType() == Material.CHEST);
            return new NetworkDiscovery(cfg, containers).discover(w.block(x, y, z));
        }
    }

    /** ต้นทาง: chest (0,0,-1) <- sticky piston (0,0,0) หันทิศเหนือ */
    private static Layout withInput() {
        Layout l = new Layout();
        l.set(0, 0, -1, Material.CHEST);
        l.piston(0, 0, 0, Material.STICKY_PISTON, BlockFace.NORTH);
        return l;
    }

    @Test
    void sourceIsEmptyFollowsTheSourceInventory() {
        Layout l = withInput();
        ContainerAccess containers = mock(ContainerAccess.class);
        Inventory inv = mock(Inventory.class);
        when(containers.inventoryOf(l.w.block(0, 0, -1))).thenReturn(inv);
        NetworkDiscovery d = new NetworkDiscovery(mock(PipeConfig.class), containers);

        when(inv.isEmpty()).thenReturn(true);
        assertTrue(d.sourceIsEmpty(l.w.block(0, 0, 0)));
        when(inv.isEmpty()).thenReturn(false);
        assertFalse(d.sourceIsEmpty(l.w.block(0, 0, 0)));
    }

    @Test
    void sourceIsEmptyAnswersFalseWhenUnsure() {
        // กล่องที่ท่อห้ามแตะ (inventoryOf = null) หรืออ่านแล้วพัง -> ห้ามตัดรอบทิ้ง ให้ discover ตัดสินเอง
        Layout l = withInput();
        ContainerAccess containers = mock(ContainerAccess.class);
        NetworkDiscovery d = new NetworkDiscovery(mock(PipeConfig.class), containers);
        assertFalse(d.sourceIsEmpty(l.w.block(0, 0, 0)));

        Inventory broken = mock(Inventory.class);
        when(broken.isEmpty()).thenThrow(new IllegalStateException("plugin inventory"));
        when(containers.inventoryOf(l.w.block(0, 0, -1))).thenReturn(broken);
        assertFalse(d.sourceIsEmpty(l.w.block(0, 0, 0)));
    }

    @Test
    void branchesDoNotAddUpTowardsMaxPipeLength() {
        // เครื่องคัดแยก: ลำต้น 20 ก้อนตาม +z แตกกิ่งยาว 5 ก้อนไป +x ทุก 2 ก้อน (10 กิ่ง) = 70 ก้อน
        // ทางที่ยาวที่สุดแค่ ~25 ก้อน เดิมนับรวมทุกกิ่งแล้วชนเพดาน 64 ทั้งท่อเงียบ
        Layout l = withInput();
        for (int z = 1; z <= 20; z++) {
            l.set(0, 0, z, Material.LIME_STAINED_GLASS);
            if (z % 2 == 0) {
                for (int x = 1; x <= 5; x++) {
                    l.set(x, 0, z, Material.LIME_STAINED_GLASS);
                }
                l.outputUp(5, 1, z);
            }
        }
        l.bake(-2, 7, -2, 3, -2, 22);

        NetworkDiscovery.Result r = l.discover(64, 0, 0, 0);
        assertNotNull(r.network(), "กิ่งเยอะแต่ไม่มีทางไหนยาวเกิน 64 ต้องใช้ได้");
        assertEquals(70, r.network().pipeBlocks().size());
        assertEquals(10, r.network().outputs().size());
    }

    @Test
    void pipeLongerThanMaxLengthIsRefusedWithReason() {
        // TESTING.md 2e: ตั้ง 8 แล้วต่อ 12 ก้อน -> ไม่ทำงาน (แต่ตอนนี้บอกเหตุผล)
        Layout l = withInput();
        for (int z = 1; z <= 12; z++) {
            l.set(0, 0, z, Material.LIME_STAINED_GLASS);
        }
        l.outputUp(0, 1, 12);
        l.bake(-2, 2, -2, 3, -2, 14);

        NetworkDiscovery.Result r = l.discover(8, 0, 0, 0);
        assertNull(r.network());
        assertEquals(NetworkDiscovery.Problem.TOO_LONG, r.problem());

        NetworkDiscovery.Result ok = l.discover(12, 0, 0, 0);
        assertNotNull(ok.network(), "ยาวเท่าเพดานพอดีต้องใช้ได้");
    }

    @Test
    void neighbouringPipeOfAnotherColourWithoutOutputIsIgnored() {
        // ท่อเขียวของเรา + ท่อแดงที่วางชิดข้าง sticky piston แต่ไม่มี output
        Layout l = withInput();
        for (int z = 1; z <= 4; z++) {
            l.set(0, 0, z, Material.LIME_STAINED_GLASS);
        }
        l.outputUp(0, 1, 4);
        for (int z = -2; z <= 4; z++) {
            l.set(1, 0, z, Material.RED_STAINED_GLASS);
        }
        l.bake(-2, 3, -2, 3, -4, 6);

        NetworkDiscovery.Result r = l.discover(64, 0, 0, 0);
        assertNotNull(r.network(), "สีที่ต่อถึง output มีสีเดียว -> ใช้สีนั้น");
        assertEquals(Material.LIME_STAINED_GLASS, r.network().glassMaterial());
    }

    @Test
    void twoColoursThatBothReachOutputsAreRefusedWithReason() {
        Layout l = withInput();
        for (int z = 1; z <= 4; z++) {
            l.set(0, 0, z, Material.LIME_STAINED_GLASS);
        }
        l.outputUp(0, 1, 4);
        for (int z = -2; z <= 4; z++) {
            l.set(1, 0, z, Material.RED_STAINED_GLASS);
        }
        l.outputUp(1, 1, -2);
        l.bake(-2, 3, -2, 3, -4, 6);

        NetworkDiscovery.Result r = l.discover(64, 0, 0, 0);
        assertNull(r.network());
        assertEquals(NetworkDiscovery.Problem.MIXED_COLOURS, r.problem());
    }

    @Test
    void outputPistonIsReachableFromEveryGlassItTouches() {
        // ท่อแยกสองทางจาก (0,0,1): ไป (0,0,2) กับ (1,0,1) — output piston (1,0,2) ติดทั้งสองก้อน
        // ค้นเจอจาก (0,0,2) ก่อน ถ้า filter บนก้อนนั้นกันไอเทมไว้ ไอเทมต้องยังเข้า output นี้ได้จาก (1,0,1)
        Layout l = withInput();
        l.set(0, 0, 1, Material.GLASS);
        l.set(0, 0, 2, Material.GLASS);
        l.set(1, 0, 1, Material.GLASS);
        l.piston(1, 0, 2, Material.PISTON, BlockFace.UP);
        l.set(1, 1, 2, Material.CHEST);
        l.bake(-2, 4, -2, 3, -2, 5);

        PipeNetwork net = l.discover(64, 0, 0, 0).network();
        assertNotNull(net);
        assertEquals(1, net.outputs().size());
        PipeOutput out = net.outputs().get(0);
        assertTrue(net.outputsAtGlass(l.w.loc(0, 0, 2)).contains(out));
        assertTrue(net.outputsAtGlass(l.w.loc(1, 0, 1)).contains(out));

        // filter บนก้อน (0,0,2) รับแค่เพชร -> เหล็กต้องไปเข้า output ผ่าน (1,0,1)
        ItemStack iron = mock(ItemStack.class);
        when(iron.getType()).thenReturn(Material.IRON_INGOT);
        ItemStack diamond = mock(ItemStack.class);
        when(diamond.getType()).thenReturn(Material.DIAMOND);
        Map<Location, List<ItemStack>> gates = new HashMap<>();
        gates.put(l.w.loc(0, 0, 2), List.of(diamond));
        List<PipeOutput> route = new PipeRouter(MatchMode.TYPE)
                .route(net, iron, FrameIndex.forTesting(gates));
        assertEquals(List.of(out), route);
    }
}
