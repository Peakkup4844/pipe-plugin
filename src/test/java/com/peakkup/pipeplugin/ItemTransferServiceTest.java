package com.peakkup.pipeplugin;

import com.tcoded.folialib.FoliaLib;
import com.tcoded.folialib.impl.PlatformScheduler;
import com.tcoded.folialib.wrapper.task.WrappedTask;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Container;
import org.bukkit.event.Event;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyFloat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * เทสต์ทั้งรอบของ {@link ItemTransferService} (สแกนเฟรม → ดูด → ใส่ → คืน) บนโลกจำลอง
 *
 * <p>ใช้ของจริงทุกชั้นที่ตัดสินเรื่องของ ({@link ContainerAccess}, {@link SlotRules}, {@link InventoryOps},
 * {@link RegionExecutor}) — mock แค่ขอบนอก: บล็อก/โลก ({@link GridWorld}), inventory แบบ CraftInventory
 * ({@link TestInventory}), scheduler ของ FoliaLib และ router (เส้นทางของแต่ละชนิดกำหนดตรง ๆ ในเทสต์)
 * region ทุกตำแหน่งเป็นของเธรดเทสต์ (= Bukkit/Paper) เว้นแต่เทสต์จะตั้งให้ปลายทางอยู่ "คนละ region" (Folia)
 *
 * <p>ผัง: กล่องต้นทาง (0,0,-1) ← sticky piston (0,0,0), กระจก (0,0,1), ปลายทางตามแต่ละเทสต์
 */
class ItemTransferServiceTest {

    @BeforeAll
    static void bukkit() {
        BukkitStub.install();
    }

    private final GridWorld w = new GridWorld();
    private final PipeConfig config = mock(PipeConfig.class);
    private final FoliaLib folia = mock(FoliaLib.class);
    private final PlatformScheduler scheduler = mock(PlatformScheduler.class);
    private final PipeRouter router = mock(PipeRouter.class);
    private final Map<Material, List<PipeOutput>> routes = new HashMap<>();
    private final ItemTransferService service;

    private final Location source = w.loc(0, 0, -1);

    ItemTransferServiceTest() {
        when(folia.getScheduler()).thenReturn(scheduler);
        when(scheduler.isOwnedByCurrentRegion(any(Location.class))).thenReturn(true);
        // ตำแหน่งที่ "ไม่ใช่ของเรา" ถูกส่งไปรันบน region ของมัน — ในเทสต์รันทันทีแต่ผ่านทาง schedule จริง
        when(scheduler.runAtLocation(any(Location.class), any())).thenAnswer(call -> {
            Consumer<WrappedTask> task = call.getArgument(1);
            task.accept(mock(WrappedTask.class));
            return CompletableFuture.completedFuture(null);
        });
        when(config.itemsPerCycle()).thenReturn(32);
        when(config.isContainerAllowed(any())).thenReturn(true);
        when(config.effectsEnabled()).thenReturn(true);
        when(router.route(any(), any(), any())).thenAnswer(call ->
                routes.getOrDefault(((ItemStack) call.getArgument(1)).getType(), List.of()));
        ContainerAccess containers = new ContainerAccess(config, ExternalStorageGuard.disabled());
        service = new ItemTransferService(new RegionExecutor(folia), config, router, mock(PipeLang.class), containers);
    }

    /** วางกล่องที่ตำแหน่งนี้: บล็อกชนิด block + inventory แบบ CraftInventory จำลอง (หนุนด้วย slots ตัวนี้) */
    private Inventory container(Location at, Material block, InventoryType type, ItemStack... slots) {
        Inventory inv = TestInventory.of(type, slots);
        Container state = mock(Container.class);
        when(state.getInventory()).thenReturn(inv);
        Block b = at.getBlock();
        when(b.getType()).thenReturn(block);
        when(b.getState()).thenReturn(state);
        return inv;
    }

    /** output piston ที่ประกบกล่อง dest ทางด้าน face (ตำแหน่ง piston = dest + face) */
    private PipeOutput output(Location dest, BlockFace face, Material destBlock) {
        Location piston = w.loc(dest.getBlockX() + face.getModX(), dest.getBlockY() + face.getModY(),
                dest.getBlockZ() + face.getModZ());
        return new PipeOutput(w.loc(0, 0, 1), piston, dest, destBlock);
    }

    private PipeNetwork network(PipeOutput... outputs) {
        Map<Location, List<PipeOutput>> byGlass = new HashMap<>();
        for (PipeOutput out : outputs) {
            byGlass.computeIfAbsent(out.glassBlock(), k -> new ArrayList<>()).add(out);
        }
        return new PipeNetwork(w.loc(0, 0, 0), source, Material.GLASS, Set.of(w.loc(0, 0, 1)),
                List.of(outputs), byGlass);
    }

    private void verifyNoSound() {
        verify(w.world, never()).playSound(any(Location.class), any(Sound.class), anyFloat(), anyFloat());
    }

    // ------------------------------------------------------------------
    // ปลายทางเต็มต้องไม่ทำให้ท่อตัน
    // ------------------------------------------------------------------

    @Test
    void aFullDestinationForTheFirstTypeDoesNotStopTheNextType() {
        // ต้นทาง: หินกรวดมาก่อน (ปลายทางเดียวของมันเต็ม) แล้วค่อยดิน (ปลายทางของมันว่าง)
        // เดิม: เลือกหินกรวดทุก pulse -> ดูดออก ยัดไม่ลง คืนกลับ -> ดินไม่มีวันได้ไป เครื่องคัดแยกหยุดทั้งเครื่อง
        Inventory src = container(source, Material.CHEST, InventoryType.CHEST, TestInventory.chest(
                new ItemStack(Material.COBBLESTONE, 10), new ItemStack(Material.DIRT, 10)));
        Location cobbleLoc = w.loc(3, 0, 0);
        Location dirtLoc = w.loc(3, 0, 2);
        Inventory cobbleChest = container(cobbleLoc, Material.CHEST, InventoryType.CHEST,
                TestInventory.fullChestOf(Material.COBBLESTONE));
        Inventory dirtChest = container(dirtLoc, Material.CHEST, InventoryType.CHEST, new ItemStack[27]);
        PipeOutput toCobble = output(cobbleLoc, BlockFace.WEST, Material.CHEST);
        PipeOutput toDirt = output(dirtLoc, BlockFace.WEST, Material.CHEST);
        routes.put(Material.COBBLESTONE, List.of(toCobble));
        routes.put(Material.DIRT, List.of(toDirt));
        PipeNetwork net = network(toCobble, toDirt);

        service.transfer(net);

        assertEquals(10, TestInventory.count(dirtChest, Material.DIRT), "ดินต้องไปถึงกล่องของมัน");
        assertEquals(0, TestInventory.count(src, Material.DIRT));
        assertEquals(10, TestInventory.amount(src, 0), "หินกรวดอยู่ช่องเดิม ไม่ถูกแตะ");
        assertEquals(27 * 64, TestInventory.count(cobbleChest, Material.COBBLESTONE));
        verify(cobbleChest, never()).addItem(any(ItemStack[].class));
        assertTrue(net.tryAcquire(), "ท่อต้องถูกปลดล็อกแล้ว");
    }

    @Test
    void whenEveryDestinationIsFullNothingLeavesTheSource() {
        Inventory src = container(source, Material.CHEST, InventoryType.CHEST, TestInventory.chest(
                new ItemStack(Material.COBBLESTONE, 10), null, new ItemStack(Material.DIRT, 5)));
        Location destLoc = w.loc(3, 0, 0);
        Inventory full = container(destLoc, Material.CHEST, InventoryType.CHEST,
                TestInventory.fullChestOf(Material.STONE));
        PipeOutput out = output(destLoc, BlockFace.WEST, Material.CHEST);
        routes.put(Material.COBBLESTONE, List.of(out));
        routes.put(Material.DIRT, List.of(out));
        PipeNetwork net = network(out);

        service.transfer(net);

        verify(src, never()).setItem(anyInt(), any()); // ไม่มีการดูดออกแล้วคืนกลับวนทุก pulse
        verify(full, never()).addItem(any(ItemStack[].class));
        verifyNoSound();
        assertTrue(net.tryAcquire(), "ท่อต้องไม่ค้าง busy");
    }

    @Test
    void anOutputDroppedAsFullIsNeverTriedSoItFiresNoMoveEvent() {
        when(config.callInventoryMoveEvent()).thenReturn(true);
        PluginManager plugins = BukkitStub.pluginManager();
        clearInvocations(plugins);
        Inventory src = container(source, Material.CHEST, InventoryType.CHEST,
                TestInventory.chest(new ItemStack(Material.DIRT, 10)));
        Location fullLoc = w.loc(3, 0, 0);
        Location freeLoc = w.loc(3, 0, 2);
        Inventory full = container(fullLoc, Material.CHEST, InventoryType.CHEST,
                TestInventory.fullChestOf(Material.DIRT));
        Inventory free = container(freeLoc, Material.CHEST, InventoryType.CHEST, new ItemStack[27]);
        PipeOutput first = output(fullLoc, BlockFace.WEST, Material.CHEST);
        PipeOutput second = output(freeLoc, BlockFace.WEST, Material.CHEST);
        routes.put(Material.DIRT, List.of(first, second));

        service.transfer(network(first, second));

        ArgumentCaptor<Event> events = ArgumentCaptor.forClass(Event.class);
        verify(plugins, atLeastOnce()).callEvent(events.capture());
        List<InventoryMoveItemEvent> moves = new ArrayList<>();
        for (Event e : events.getAllValues()) {
            if (e instanceof InventoryMoveItemEvent move && move.getSource() == src) {
                moves.add(move);
            }
        }
        // ยิงเฉพาะ output ที่ถูกลองใส่จริง — ครั้งละสองอีเวนต์ (ตรวจฝั่งต้นทาง + ฝั่งปลายทาง) ดูเทสต์ข้างล่าง
        assertEquals(2, moves.size(), "ยิงเฉพาะ output ที่ถูกลองใส่จริง");
        for (InventoryMoveItemEvent move : moves) {
            assertSame(free, move.getDestination());
        }
        assertEquals(10, TestInventory.count(free, Material.DIRT));
        verify(full, never()).addItem(any(ItemStack[].class));
    }

    // ------------------------------------------------------------------
    // ปลั๊กอินป้องกัน: ต้องตรวจได้ทั้งฝั่งต้นทางและฝั่งปลายทาง และ output ที่ถูกปฏิเสธต้องไม่ทำให้ท่อตัน
    // ------------------------------------------------------------------

    @Test
    void theDestinationSideIsOfferedToProtectionPluginsToo() {
        // WorldGuard/LWC ตรวจเฉพาะฝั่งที่ไม่ใช่ initiator: ถ้ายิงแต่แบบ initiator = ปลายทาง (แบบเดิม) กล่องปลายทางที่ล็อกไว้
        // จะไม่ถูกตรวจเลย ผู้เล่นเอา output piston ไปจ่อกล่องคนอื่นแล้วยัดของเข้าไปได้ — ปลั๊กอินที่ปฏิเสธฝั่งปลายทาง
        // (เห็นอีเวนต์ที่ initiator = ต้นทาง) ต้องหยุดการย้ายได้
        when(config.callInventoryMoveEvent()).thenReturn(true);
        PluginManager plugins = BukkitStub.pluginManager();
        Inventory src = container(source, Material.CHEST, InventoryType.CHEST,
                TestInventory.chest(new ItemStack(Material.DIRT, 10)));
        Location lockedLoc = w.loc(3, 0, 0);
        Inventory locked = container(lockedLoc, Material.CHEST, InventoryType.CHEST, new ItemStack[27]);
        PipeOutput out = output(lockedLoc, BlockFace.WEST, Material.CHEST);
        routes.put(Material.DIRT, List.of(out));
        doAnswer(call -> {
            if (call.getArgument(0) instanceof InventoryMoveItemEvent move
                    && move.getInitiator() == move.getSource()) {
                move.setCancelled(true); // ปลั๊กอินที่ห้ามยัดของเข้ากล่องนี้
            }
            return null;
        }).when(plugins).callEvent(any());
        try {
            PipeNetwork net = network(out);
            service.transfer(net);

            assertEquals(0, TestInventory.count(locked, Material.DIRT), "ห้ามมีของเข้ากล่องที่ถูกป้องกัน");
            assertEquals(10, TestInventory.amount(src, 0));
            assertTrue(net.tryAcquire());
        } finally {
            reset(plugins);
        }
    }

    @Test
    void aTypeWhoseOnlyOutputIsRefusedDoesNotHoldUpTheNextType() {
        // เพชรช่องแรกไปได้แค่กล่องที่ปลั๊กอินป้องกันปฏิเสธ — เดิม: เลือกเพชรทุก pulse ดูดออก ถูกยกเลิก คืนกลับ วนไป
        // เหล็กช่องถัดไปไม่มีวันได้ไป ตอนนี้ต้องถามก่อนดูด แล้วข้ามไปชนิดถัดไปเหมือนปลายทางเต็ม
        when(config.callInventoryMoveEvent()).thenReturn(true);
        PluginManager plugins = BukkitStub.pluginManager();
        Inventory src = container(source, Material.CHEST, InventoryType.CHEST, TestInventory.chest(
                new ItemStack(Material.DIAMOND, 10), new ItemStack(Material.IRON_INGOT, 10)));
        Location vaultLoc = w.loc(3, 0, 0);
        Location ironLoc = w.loc(3, 0, 2);
        Inventory vault = container(vaultLoc, Material.CHEST, InventoryType.CHEST, new ItemStack[27]);
        Inventory ironChest = container(ironLoc, Material.CHEST, InventoryType.CHEST, new ItemStack[27]);
        PipeOutput toVault = output(vaultLoc, BlockFace.WEST, Material.CHEST);
        PipeOutput toIron = output(ironLoc, BlockFace.WEST, Material.CHEST);
        routes.put(Material.DIAMOND, List.of(toVault));
        routes.put(Material.IRON_INGOT, List.of(toIron));
        doAnswer(call -> {
            if (call.getArgument(0) instanceof InventoryMoveItemEvent move && move.getDestination() == vault) {
                move.setCancelled(true);
            }
            return null;
        }).when(plugins).callEvent(any());
        try {
            PipeNetwork net = network(toVault, toIron);
            service.transfer(net);

            assertEquals(10, TestInventory.count(ironChest, Material.IRON_INGOT), "เหล็กต้องไปถึงกล่องของมัน");
            assertEquals(0, TestInventory.count(vault, Material.DIAMOND));
            assertEquals(10, TestInventory.amount(src, 0), "เพชรอยู่ช่องเดิม");
            verify(src, never()).setItem(eq(0), any()); // เพชรไม่ถูกดูดออกมาเลย
            assertTrue(net.tryAcquire());
        } finally {
            reset(plugins);
        }
    }

    // ------------------------------------------------------------------
    // ด่านนับของฝั่งปลายทาง
    // ------------------------------------------------------------------

    @Test
    void itemsADestinationKeptAreNotAlsoReturnedEvenIfItClaimedNotToTakeThem() {
        // กล่องที่ addItem "บอกว่ารับไม่ได้" แต่จริง ๆ เก็บไว้แล้ว — เดิมของส่วนนั้นถูกคืนต้นทางซ้ำอีกชุด = dupe
        Inventory src = container(source, Material.CHEST, InventoryType.CHEST,
                TestInventory.chest(new ItemStack(Material.DIRT, 10)));
        Location destLoc = w.loc(3, 0, 0);
        ItemStack[] destSlots = new ItemStack[27];
        Inventory liar = container(destLoc, Material.CHEST, InventoryType.CHEST, destSlots);
        doAnswer(call -> {
            ItemStack[] items = (ItemStack[]) call.getRawArguments()[0];
            HashMap<Integer, ItemStack> claimedLeftover = new HashMap<>();
            for (int i = 0; i < items.length; i++) {
                destSlots[i] = items[i].clone();  // เก็บจริง...
                claimedLeftover.put(i, items[i]); // ...แต่รายงานว่าไม่ได้เก็บ
            }
            return claimedLeftover;
        }).when(liar).addItem(any(ItemStack[].class));
        PipeOutput out = output(destLoc, BlockFace.WEST, Material.CHEST);
        routes.put(Material.DIRT, List.of(out));

        service.transfer(network(out));

        assertEquals(10, TestInventory.count(liar, Material.DIRT));
        assertEquals(0, TestInventory.count(src, Material.DIRT), "ของที่ปลายทางเก็บไว้แล้วห้ามโผล่ที่ต้นทางอีก");
    }

    // ------------------------------------------------------------------
    // เอฟเฟกต์ที่ต้นทาง = มีของถึงปลายทางจริงเท่านั้น
    // ------------------------------------------------------------------

    @Test
    void bothEndsPlayTheirEffectWhenItemsArrive() {
        container(source, Material.CHEST, InventoryType.CHEST, TestInventory.chest(new ItemStack(Material.DIRT, 10)));
        Location destLoc = w.loc(3, 0, 0);
        container(destLoc, Material.CHEST, InventoryType.CHEST, new ItemStack[27]);
        PipeOutput out = output(destLoc, BlockFace.WEST, Material.CHEST);
        routes.put(Material.DIRT, List.of(out));

        service.transfer(network(out));

        verify(w.world).playSound(eq(source), any(Sound.class), anyFloat(), anyFloat());
        verify(w.world).playSound(eq(destLoc), any(Sound.class), anyFloat(), anyFloat());
    }

    @Test
    void aCrossRegionDestinationThatTurnsOutFullLeavesTheSourceSilentAndUntouched() {
        // Folia: ปลายทางอยู่คนละ region อ่านจากต้นทางไม่ได้ -> ยังถูกลองใส่เหมือนเดิม แต่เต็ม -> ของกลับช่องเดิม
        // เดิมต้นทางเล่นเสียง/particle ทุก pulse ทั้งที่ไม่มีอะไรไปไหน (เล่นทันทีหลังดูด)
        Inventory src = container(source, Material.CHEST, InventoryType.CHEST,
                TestInventory.chest(null, null, new ItemStack(Material.DIRT, 10)));
        Location destLoc = w.loc(40, 0, 0);
        Inventory full = container(destLoc, Material.CHEST, InventoryType.CHEST,
                TestInventory.fullChestOf(Material.DIRT));
        when(scheduler.isOwnedByCurrentRegion(destLoc)).thenReturn(false);
        PipeOutput out = output(destLoc, BlockFace.WEST, Material.CHEST);
        routes.put(Material.DIRT, List.of(out));
        PipeNetwork net = network(out);

        service.transfer(net);

        verify(full).addItem(any(ItemStack[].class)); // ไม่รู้ล่วงหน้าว่าเต็ม จึงยังถูกลองตามเดิม
        assertEquals(10, TestInventory.amount(src, 2), "คืนกลับช่องเดิมครบ");
        assertEquals(10, TestInventory.count(src, Material.DIRT));
        verifyNoSound();
        assertTrue(net.tryAcquire());
    }

    // ------------------------------------------------------------------
    // เตา / แท่นปรุงยา: ช่องถูกต้องทั้งขาเข้าและขาออก
    // ------------------------------------------------------------------

    @Test
    void aFurnaceFedFromTheTopNeverGetsOreInItsFuelOrResultSlot() {
        Inventory src = container(source, Material.CHEST, InventoryType.CHEST,
                TestInventory.chest(new ItemStack(Material.RAW_IRON, 10)));
        Location furnaceLoc = w.loc(3, 0, 0);
        Inventory furnace = container(furnaceLoc, Material.FURNACE, InventoryType.FURNACE,
                new ItemStack(Material.RAW_IRON, 60), null, null);
        PipeOutput top = output(furnaceLoc, BlockFace.UP, Material.FURNACE); // piston บนเตา หันลง
        routes.put(Material.RAW_IRON, List.of(top));

        service.transfer(network(top));

        assertEquals(64, TestInventory.amount(furnace, 0));
        assertNull(furnace.getItem(1), "เดิม: แร่ที่เหลือล้นลงช่องเชื้อเพลิง");
        assertNull(furnace.getItem(2), "...แล้วช่องผลลัพธ์ เตาหยุดทำงาน");
        assertEquals(6, TestInventory.amount(src, 0), "ส่วนที่ลงไม่ได้กลับช่องเดิม");
    }

    @Test
    void aFurnaceFedFromTheSideSkipsOreAndTakesTheFuelBehindIt() {
        Inventory src = container(source, Material.CHEST, InventoryType.CHEST, TestInventory.chest(
                new ItemStack(Material.RAW_IRON, 10), new ItemStack(Material.COAL, 10)));
        Location furnaceLoc = w.loc(3, 0, 0);
        Inventory furnace = container(furnaceLoc, Material.FURNACE, InventoryType.FURNACE, new ItemStack[3]);
        PipeOutput side = output(furnaceLoc, BlockFace.NORTH, Material.FURNACE);
        routes.put(Material.RAW_IRON, List.of(side));
        routes.put(Material.COAL, List.of(side));

        service.transfer(network(side));

        assertEquals(10, TestInventory.amount(furnace, 1), "ถ่านลงช่องเชื้อเพลิง");
        assertNull(furnace.getItem(0), "แร่เข้าทางข้างไม่ได้");
        assertEquals(10, TestInventory.amount(src, 0), "แร่ค้างต้นทางโดยไม่ถูกดูดออกมาเลย");
        assertNull(src.getItem(1));
    }

    @Test
    void aFurnaceAsSourceGivesUpOnlyItsResults() {
        Inventory furnace = container(source, Material.FURNACE, InventoryType.FURNACE,
                new ItemStack(Material.RAW_IRON, 5), new ItemStack(Material.COAL, 3),
                new ItemStack(Material.IRON_INGOT, 7));
        Location chestLoc = w.loc(3, 0, 0);
        Inventory chest = container(chestLoc, Material.CHEST, InventoryType.CHEST, new ItemStack[27]);
        PipeOutput out = output(chestLoc, BlockFace.WEST, Material.CHEST);
        for (Material m : new Material[]{Material.RAW_IRON, Material.COAL, Material.IRON_INGOT}) {
            routes.put(m, List.of(out));
        }

        service.transfer(network(out));

        assertEquals(7, TestInventory.count(chest, Material.IRON_INGOT));
        assertEquals(0, TestInventory.count(chest, Material.RAW_IRON), "เดิม: ดึงแร่ดิบที่รอเผาออกไปก่อน");
        assertEquals(5, TestInventory.amount(furnace, 0));
        assertEquals(3, TestInventory.amount(furnace, 1));
        assertNull(furnace.getItem(2));
    }

    @Test
    void aBrewingStandFedFromTheSideGetsOneBottlePerBottleSlot() {
        Inventory src = container(source, Material.CHEST, InventoryType.CHEST,
                TestInventory.chest(new ItemStack(Material.GLASS_BOTTLE, 64)));
        Location standLoc = w.loc(3, 0, 0);
        Inventory stand = container(standLoc, Material.BREWING_STAND, InventoryType.BREWING, new ItemStack[5]);
        PipeOutput side = output(standLoc, BlockFace.WEST, Material.BREWING_STAND);
        routes.put(Material.GLASS_BOTTLE, List.of(side));

        service.transfer(network(side));

        for (int slot = 0; slot <= 2; slot++) {
            assertEquals(1, TestInventory.amount(stand, slot), "ช่องขวด " + slot + " ได้ใบเดียว");
        }
        assertNull(stand.getItem(3));
        assertNull(stand.getItem(4));
        assertEquals(61, TestInventory.amount(src, 0), "ที่เหลือกลับช่องเดิม");
    }

    @Test
    void resultsThatCannotGoBackToTheirSlotNeverEnterTheFurnaceInputOrFuelSlot() {
        // รอบที่พาดข้าม region: ระหว่างที่ของอยู่ในมือ มีคนวางทองลงช่องผลลัพธ์ที่เพิ่งว่าง
        // -> คืนช่องเดิมไม่ได้ เดิมตกไป addItem ซึ่งยัดเหล็กลงช่องวัตถุดิบ (เตาตัน) ตอนนี้ต้อง drop แทน
        ItemStack[] furnaceSlots = {null, null, new ItemStack(Material.IRON_INGOT, 7)};
        container(source, Material.FURNACE, InventoryType.FURNACE, furnaceSlots);
        Location destLoc = w.loc(40, 0, 0);
        Inventory remote = container(destLoc, Material.CHEST, InventoryType.CHEST,
                TestInventory.fullChestOf(Material.DIRT));
        when(scheduler.isOwnedByCurrentRegion(destLoc)).thenReturn(false);
        doAnswer(call -> {
            furnaceSlots[2] = new ItemStack(Material.GOLD_INGOT, 1);
            ItemStack[] items = (ItemStack[]) call.getRawArguments()[0];
            HashMap<Integer, ItemStack> nothingFits = new HashMap<>();
            for (int i = 0; i < items.length; i++) {
                nothingFits.put(i, items[i]);
            }
            return nothingFits;
        }).when(remote).addItem(any(ItemStack[].class));
        PipeOutput out = output(destLoc, BlockFace.WEST, Material.CHEST);
        routes.put(Material.IRON_INGOT, List.of(out));

        service.transfer(network(out));

        assertNull(furnaceSlots[0], "ผลลัพธ์ห้ามกลับเข้าช่องวัตถุดิบ");
        assertNull(furnaceSlots[1], "...หรือช่องเชื้อเพลิง");
        assertEquals(Material.GOLD_INGOT, furnaceSlots[2].getType(), "ของคนอื่นไม่ถูกทับ");
        verify(w.world).dropItemNaturally(any(Location.class),
                argThat(s -> s.getType() == Material.IRON_INGOT && s.getAmount() == 7));
    }
}
