package com.peakkup.pipeplugin;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.math.BigInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * เทสต์ "บัญชีดำระหว่างรัน" ของ {@link ContainerAccess} — ชั้นที่ 3 ของการกันกล่องปลอม
 *
 * <p>เหตุผลที่ต้องมีชั้นนี้: storage unit ของ WildChests เป็นบล็อก CHEST จริง และ inventory
 * ที่ได้ก็เป็นคลาสของเซิร์ฟเวอร์เอง ทั้งชั้นที่ 1 (ถาม API) และชั้นที่ 2 (ดูคลาส inventory)
 * จึงมองไม่เห็นถ้า API ตอบว่าไม่รู้จักกล่องใบนั้น เหลือแค่การนับของจริงเท่านั้นที่จับได้
 * พอจับได้แล้วต้อง "เลิกยุ่งถาวร" ไม่งั้นจะเสียหายซ้ำทุก pulse
 */
class ContainerAccessTest {

    @BeforeAll
    static void bukkit() {
        BukkitStub.install(); // trueCount -> countMatching -> isSimilar ต้องมี ItemFactory
    }

    private static final World WORLD = mockWorld("world");

    private static World mockWorld(String name) {
        World w = mock(World.class);
        lenient().when(w.getName()).thenReturn(name);
        return w;
    }

    /** ContainerAccess ที่เปิดทุก container และปิดชั้นที่ 1/2 ไว้ เพื่อเทสบัญชีดำล้วน ๆ */
    private static ContainerAccess accessAllowingEverything() {
        return accessWith(ExternalStorageGuard.disabled());
    }

    /** เทียบไอเทมด้วย Material ล้วน — isSimilar ต้องใช้ ItemFactory ของเซิร์ฟเวอร์ซึ่งไม่มีในเทสต์ */
    private static ContainerAccess accessWith(ExternalStorageGuard guard) {
        YamlConfiguration raw = new YamlConfiguration();
        raw.set("filter-match", "TYPE");
        PipePlugin plugin = mock(PipePlugin.class);
        when(plugin.getConfig()).thenReturn(raw);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("ContainerAccessTest"));
        return new ContainerAccess(new PipeConfig(plugin, mock(PipeLang.class)), guard);
    }

    /**
     * guard ปลอมที่ทำตัวเหมือนเจ้าของ storage unit: รู้จำนวนจริงของกล่องใบเดียวที่ระบุไว้
     * กล่องอื่น ๆ ตอบ null = "ไม่รู้จัก" เพื่อให้ ContainerAccess ตกไปนับจาก inventory เอง
     */
    private static final class FakeOwner extends ExternalStorageGuard {
        private final String unit;
        private BigInteger amount;

        FakeOwner(Location unit, BigInteger amount) {
            super(false);
            this.unit = unit.getBlockX() + "," + unit.getBlockY() + "," + unit.getBlockZ();
            this.amount = amount;
        }

        @Override
        public BigInteger reportedCount(Location loc, ItemStack proto) {
            if (loc == null) {
                return null;
            }
            String key = loc.getBlockX() + "," + loc.getBlockY() + "," + loc.getBlockZ();
            return unit.equals(key) ? amount : null;
        }
    }

    /** inventory ที่ "วาดสต๊าคโชว์" ค้างไว้ 64 ชิ้นตลอด ไม่ว่าของจริงจะเข้าออกเท่าไหร่ */
    private static Inventory redrawingDisplay() {
        Inventory inv = mock(Inventory.class);
        lenient().when(inv.getContents())
                .thenReturn(new ItemStack[]{new ItemStack(Material.DIAMOND, 64)});
        return inv;
    }

    /** chest ปกติที่มี inventory ใช้ได้ */
    private static Block chestAt(Location loc) {
        Inventory inv = mock(Inventory.class);
        Container state = mock(Container.class);
        lenient().when(state.getInventory()).thenReturn(inv);

        Block block = mock(Block.class);
        lenient().when(block.getType()).thenReturn(Material.CHEST);
        lenient().when(block.getLocation()).thenReturn(loc);
        lenient().when(block.getState()).thenReturn(state);
        return block;
    }

    @Test
    void anOrdinaryChestIsUsable() {
        ContainerAccess access = accessAllowingEverything();
        Block chest = chestAt(new Location(WORLD, 448, 70, -178));

        assertNotNull(access.inventoryOf(chest));
        assertTrue(access.isUsable(chest));
    }

    @Test
    void distrustedContainerIsNeverTouchedAgain() {
        ContainerAccess access = accessAllowingEverything();
        Location loc = new Location(WORLD, 448, 70, -178);
        Block chest = chestAt(loc);
        assertTrue(access.isUsable(chest), "ก่อนขึ้นบัญชีดำต้องใช้ได้ปกติ");

        assertTrue(access.distrust(loc), "ขึ้นบัญชีดำครั้งแรกต้องได้ true");

        assertNull(access.inventoryOf(chest), "ขึ้นบัญชีดำแล้วห้ามคืน inventory อีก");
        assertFalse(access.isUsable(chest), "ค้นท่อก็ต้องไม่เจอกล่องนี้อีก (ท่อหยุดเอง)");
        assertTrue(access.isDistrusted(loc));
    }

    @Test
    void distrustReportsOnlyTheFirstTimeSoTheWarningIsLoggedOnce() {
        // ท่อสองเส้นที่ใช้กล่องต้นทางใบเดียวกันอาจชนเงื่อนไขพร้อมกันคนละ region
        // ค่าที่คืนกลับคือสิ่งที่ใช้กันการเตือนซ้ำ จึงต้องเป็น true แค่ครั้งเดียวเท่านั้น
        ContainerAccess access = accessAllowingEverything();
        Location loc = new Location(WORLD, 10, 64, 10);

        assertTrue(access.distrust(loc));
        assertFalse(access.distrust(loc));
        assertFalse(access.distrust(new Location(WORLD, 10, 64, 10)), "Location คนละ object ก็ต้องนับเป็นใบเดิม");
    }

    @Test
    void distrustingADoubleChestCoversBothHalves() {
        // double chest = inventory ก้อนเดียวผ่านบล็อกสองก้อน — ขึ้นบัญชีดำแค่ซีกที่ท่อแตะ
        // ท่ออีกเส้นที่แตะอีกซีกจะใช้ inventory เดิมแล้วเสียหายได้อีกรอบ
        ContainerAccess access = accessAllowingEverything();
        Location left = new Location(WORLD, 20, 64, 20);
        Location right = new Location(WORLD, 21, 64, 20);
        Inventory leftHalf = mock(Inventory.class);
        Inventory rightHalf = mock(Inventory.class);
        when(leftHalf.getLocation()).thenReturn(left);
        when(rightHalf.getLocation()).thenReturn(right);
        DoubleChestInventory both = mock(DoubleChestInventory.class);
        when(both.getLeftSide()).thenReturn(leftHalf);
        when(both.getRightSide()).thenReturn(rightHalf);

        assertTrue(access.distrust(left, both), "ครั้งแรกของตำแหน่งที่ท่อแตะ");

        assertTrue(access.isDistrusted(left));
        assertTrue(access.isDistrusted(right), "อีกซีกต้องโดนด้วย");
        assertFalse(access.distrust(right, both), "เตือนครั้งเดียวต่อกล่อง");
    }

    @Test
    void describingALocationWhoseWorldWasUnloadedDoesNotThrow() {
        // Location#getWorld() โยน "World unloaded" แทนการคืน null — ข้อความเตือนเรื่องของหายต้องยังพิมพ์ได้
        Location loc = new Location(mockWorld("gone"), 1, 2, 3) {
            @Override
            public World getWorld() {
                throw new IllegalArgumentException("World unloaded");
            }
        };
        assertNull(ContainerAccess.worldOf(loc));
        assertEquals("? 1,2,3", ContainerAccess.describe(loc));
    }

    @Test
    void distrustIgnoresYawAndPitch() {
        // Location.equals รวม yaw/pitch ด้วย ถ้าใช้ Location เป็น key ตรง ๆ กล่องใบเดียวกัน
        // ที่ถูกอ้างด้วยมุมต่างกันจะกลายเป็นคนละใบ = บัญชีดำรั่ว
        ContainerAccess access = accessAllowingEverything();
        access.distrust(new Location(WORLD, 5, 65, 5, 90f, 45f));

        assertTrue(access.isDistrusted(new Location(WORLD, 5, 65, 5)));
        assertNull(access.inventoryOf(chestAt(new Location(WORLD, 5, 65, 5))));
    }

    @Test
    void distrustingOneContainerDoesNotAffectItsNeighbour() {
        ContainerAccess access = accessAllowingEverything();
        Location bad = new Location(WORLD, 448, 70, -178);
        Location good = new Location(WORLD, 449, 70, -178);

        access.distrust(bad);

        assertNull(access.inventoryOf(chestAt(bad)));
        assertNotNull(access.inventoryOf(chestAt(good)), "กล่องข้าง ๆ ต้องไม่โดนหางเลข");
    }

    @Test
    void containersInDifferentWorldsAreTrackedSeparately() {
        ContainerAccess access = accessAllowingEverything();
        Location overworld = new Location(WORLD, 0, 64, 0);
        Location nether = new Location(mockWorld("world_nether"), 0, 64, 0);

        access.distrust(overworld);

        assertTrue(access.isDistrusted(overworld));
        assertFalse(access.isDistrusted(nether), "พิกัดเดียวกันคนละโลก = คนละกล่อง");
    }

    @Test
    void nullLocationIsHandledWithoutBlacklistingAnything() {
        ContainerAccess access = accessAllowingEverything();
        assertFalse(access.distrust(null));
        assertFalse(access.isDistrusted(null));
        assertNull(access.inventoryAt(null));
    }

    // ------------------------------------------------------------------
    // trueCount — ตัวเลขที่ด่านตรวจการอนุรักษ์ของใช้ตัดสิน
    // ------------------------------------------------------------------

    @Test
    void anOrdinaryContainerIsStillCountedFromItsOwnInventory() {
        ContainerAccess access = accessAllowingEverything(); // ไม่มีใครรายงานจำนวนจริงได้
        Inventory inv = mock(Inventory.class);
        when(inv.getContents()).thenReturn(new ItemStack[]{
                new ItemStack(Material.DIAMOND, 20), null, new ItemStack(Material.DIAMOND, 12)});

        assertEquals(BigInteger.valueOf(32),
                access.trueCount(new Location(WORLD, 1, 64, 1), inv, new ItemStack(Material.DIAMOND, 1)));
    }

    @Test
    void aStorageUnitIsCountedFromItsOwnerNotFromTheDisplayStack() {
        // นี่คือบั๊กที่ทำให้ท่อกลืนของหายทุก pulse: ดูดออก 32 แต่ inventory ยังนับได้ 64 เท่าเดิม
        // ด่านตรวจจึงสรุปว่า "ต้นทางไม่เสียของ" ทั้งที่เสียไปจริง เพราะไปนับจากสต๊าคที่วาดโชว์
        Location unit = new Location(WORLD, 448, 70, -178);
        FakeOwner owner = new FakeOwner(unit, BigInteger.valueOf(1000));
        ContainerAccess access = accessWith(owner);
        Inventory display = redrawingDisplay();
        ItemStack proto = new ItemStack(Material.DIAMOND, 1);

        BigInteger before = access.trueCount(unit, display, proto);
        owner.amount = BigInteger.valueOf(968); // ปลั๊กอินหักของจริงไป 32 แล้ววาดสต๊าค 64 กลับมา
        BigInteger after = access.trueCount(unit, display, proto);

        assertEquals(BigInteger.valueOf(64), BigInteger.valueOf(
                        InventoryOps.countMatching(display, proto)),
                "สต๊าคที่วาดโชว์ต้องเท่าเดิม — ไม่งั้นเทสต์นี้ไม่ได้จำลองอาการจริง");
        assertEquals(BigInteger.valueOf(32), before.subtract(after),
                "ต้องเห็นว่าของหายไป 32 จริง ท่อจึงจะยอมส่งของต่อแทนที่จะขึ้นบัญชีดำ");
    }

    @Test
    void aStorageUnitHoldingMoreThanIntMaxIsStillMeasuredExactly() {
        // storage unit เก็บของเป็น BigInteger ได้เกิน int หลายเท่า ถ้าเผลอย่อเป็น int
        // ผลต่างจะกลายเป็น 0 (หรือติดลบ) แล้วกล่องที่ทำงานถูกต้องจะโดนขึ้นบัญชีดำ
        Location unit = new Location(WORLD, 448, 70, -178);
        BigInteger huge = BigInteger.valueOf(Integer.MAX_VALUE).multiply(BigInteger.valueOf(5));
        FakeOwner owner = new FakeOwner(unit, huge);
        ContainerAccess access = accessWith(owner);
        ItemStack proto = new ItemStack(Material.DIAMOND, 1);

        BigInteger before = access.trueCount(unit, redrawingDisplay(), proto);
        owner.amount = huge.subtract(BigInteger.valueOf(32));
        BigInteger after = access.trueCount(unit, redrawingDisplay(), proto);

        assertEquals(BigInteger.valueOf(32), before.subtract(after));
    }

    /** mock inventory ของบล็อกชนิดที่ระบุ (ใช้ตัดสินกฎ shulker ซ้อน shulker) */
    private static Inventory invOfType(InventoryType type) {
        Inventory inv = mock(Inventory.class);
        lenient().when(inv.getType()).thenReturn(type);
        return inv;
    }

    @Test
    void anOrdinaryContainerAcceptsEveryItemType() {
        // ต้องไม่มีทางที่กล่องธรรมดาจะถูกกันไม่ให้รับของ — ตอบ "ไม่รู้" ต้องแปลว่า "รับได้"
        ContainerAccess access = accessAllowingEverything();
        Inventory chest = invOfType(InventoryType.CHEST);
        assertTrue(access.acceptsType(new Location(WORLD, 1, 64, 1), chest, new ItemStack(Material.DIRT, 1)));
        assertTrue(access.acceptsType(null, chest, new ItemStack(Material.DIRT, 1)));
        assertTrue(access.acceptsType(null, null, new ItemStack(Material.DIRT, 1)));
    }

    @Test
    void aShulkerBoxRefusesAnotherShulkerBox() {
        // Inventory#addItem ไม่เช็คกฎ canPlaceItem ของ vanilla เลย ถ้าไม่กันตรงนี้ ท่อจะยัด shulker
        // ซ้อนใน shulker ได้ทั้งที่ hopper ในเกมทำไม่ได้ = ผู้เล่นทำ NBT ซ้อนกันจนบวมเพื่อถ่วงเซิร์ฟได้
        ContainerAccess access = accessAllowingEverything();
        Location loc = new Location(WORLD, 1, 64, 1);
        Inventory shulker = invOfType(InventoryType.SHULKER_BOX);

        assertFalse(access.acceptsType(loc, shulker, new ItemStack(Material.SHULKER_BOX, 1)),
                "shulker ใส่ shulker ไม่ได้");
        assertFalse(access.acceptsType(loc, shulker, new ItemStack(Material.RED_SHULKER_BOX, 1)),
                "สีไหนก็ห้ามเหมือนกัน");
        assertTrue(access.acceptsType(loc, shulker, new ItemStack(Material.DIRT, 1)),
                "ของอย่างอื่นยังใส่ shulker ได้ตามปกติ");
        assertTrue(access.acceptsType(loc, invOfType(InventoryType.CHEST),
                        new ItemStack(Material.SHULKER_BOX, 1)),
                "shulker ลงกล่องธรรมดาได้ — vanilla ก็ให้ทำ");
    }

    @Test
    void theSameShulkerRuleIsAnsweredFromTheDestinationMaterialAlone() {
        // ต้องตอบได้โดยไม่ต้องมี Inventory ของปลายทาง ไม่งั้นฝั่งต้นทาง (คนละ region บน Folia)
        // จะคัดชนิดนี้ทิ้งตั้งแต่ต้นไม่ได้ แล้วท่อจะดูด-คืน shulker วนทุก pulse จนของอื่นไม่ได้ไป
        assertFalse(ContainerAccess.canHold(Material.SHULKER_BOX, new ItemStack(Material.SHULKER_BOX, 1)));
        assertFalse(ContainerAccess.canHold(Material.LIME_SHULKER_BOX, new ItemStack(Material.SHULKER_BOX, 1)));
        assertTrue(ContainerAccess.canHold(Material.SHULKER_BOX, new ItemStack(Material.DIRT, 1)));
        assertTrue(ContainerAccess.canHold(Material.CHEST, new ItemStack(Material.SHULKER_BOX, 1)));
        assertTrue(ContainerAccess.canHold(Material.BARREL, new ItemStack(Material.DIRT, 1)));
    }

    @Test
    void aStorageUnitHoldingAnotherTypeIsSkippedInsteadOfBlacklisted() {
        // storage unit รับได้ชนิดเดียว ถ้ายัดผิดชนิด WildChests จะโยนของทิ้งพื้นแต่ addItem บอกว่ารับครบ
        // -> ถ้าไม่ถามก่อน ด่านนับของฝั่งปลายทางจะขึ้นบัญชีดำกล่องที่ทำงานถูกต้อง
        Location unit = new Location(WORLD, 448, 70, -178);
        ContainerAccess access = accessWith(new ExternalStorageGuard(true) {
            @Override
            public boolean rejectsType(Location loc, ItemStack proto) {
                return loc != null && loc.getBlockX() == 448 && proto.getType() != Material.DIAMOND;
            }
        });
        Inventory chest = invOfType(InventoryType.CHEST);

        assertFalse(access.acceptsType(unit, chest, new ItemStack(Material.DIRT, 1)), "คนละชนิด -> ต้องข้ามไป");
        assertTrue(access.acceptsType(unit, chest, new ItemStack(Material.DIAMOND, 1)), "ชนิดเดียวกัน -> ต้องรับ");
        assertTrue(access.acceptsType(new Location(WORLD, 1, 64, 1), chest, new ItemStack(Material.DIRT, 1)),
                "กล่องอื่นต้องไม่โดนหางเลข");
    }

    @Test
    void aContainerTheOwnerDoesNotClaimFallsBackToCountingItsInventory() {
        // กล่องอื่นในโลกเดียวกันต้องไม่ถูกตอบด้วยตัวเลขของ storage unit
        Location unit = new Location(WORLD, 448, 70, -178);
        ContainerAccess access = accessWith(new FakeOwner(unit, BigInteger.valueOf(1000)));
        Inventory chest = mock(Inventory.class);
        when(chest.getContents()).thenReturn(new ItemStack[]{new ItemStack(Material.DIAMOND, 7)});

        assertEquals(BigInteger.valueOf(7),
                access.trueCount(new Location(WORLD, 449, 70, -178), chest,
                        new ItemStack(Material.DIAMOND, 1)));
    }

    // ------------------------------------------------------------------
    // canHold แบบรู้ด้านที่ท่อเข้า (คัดตั้งแต่ฝั่งต้นทาง — §4.1f)
    // ------------------------------------------------------------------

    @Test
    void canHoldWithAFaceAddsTheSlotRulesOnTopOfTheShulkerRule() {
        assertFalse(ContainerAccess.canHold(Material.SHULKER_BOX, BlockFace.UP, new ItemStack(Material.SHULKER_BOX, 1)));
        assertTrue(ContainerAccess.canHold(Material.FURNACE, BlockFace.UP, new ItemStack(Material.RAW_IRON, 1)));
        assertFalse(ContainerAccess.canHold(Material.FURNACE, BlockFace.NORTH, new ItemStack(Material.RAW_IRON, 1)),
                "เตาที่ท่อเข้าทางข้างรับแต่เชื้อเพลิง");
        assertTrue(ContainerAccess.canHold(Material.FURNACE, BlockFace.NORTH, new ItemStack(Material.COAL, 1)));
        assertFalse(ContainerAccess.canHold(Material.BREWING_STAND, BlockFace.UP, new ItemStack(Material.DIRT, 1)));
        assertTrue(ContainerAccess.canHold(Material.CHEST, BlockFace.DOWN, new ItemStack(Material.DIRT, 1)));
        // เวอร์ชันไม่รู้ด้าน = "มีด้านไหนรับได้ไหม"
        assertTrue(ContainerAccess.canHold(Material.FURNACE, new ItemStack(Material.RAW_IRON, 1)));
        assertFalse(ContainerAccess.canHold(Material.BREWING_STAND, new ItemStack(Material.DIRT, 1)));
    }

    // ------------------------------------------------------------------
    // hasRoomFor / insert / layoutOf — กล่องในโลกจำลอง
    // ------------------------------------------------------------------

    /** กล่องที่ (x,64,0) ในโลกจำลอง: บล็อกชนิด block + inventory แบบ CraftInventory จำลอง */
    private static Location containerIn(GridWorld g, int x, Material block, InventoryType type, ItemStack... slots) {
        Inventory inv = TestInventory.of(type, slots);
        Container state = mock(Container.class);
        lenient().when(state.getInventory()).thenReturn(inv);
        Block b = g.block(x, 64, 0);
        lenient().when(b.getType()).thenReturn(block);
        lenient().when(b.getState()).thenReturn(state);
        return g.loc(x, 64, 0);
    }

    @Test
    void aFullChestHasNoRoomButAnyGapCounts() {
        GridWorld g = new GridWorld();
        ContainerAccess access = accessAllowingEverything();
        ItemStack diamond = new ItemStack(Material.DIAMOND, 1);

        Location full = containerIn(g, 0, Material.CHEST, InventoryType.CHEST,
                TestInventory.fullChestOf(Material.DIAMOND));
        assertFalse(access.hasRoomFor(full, BlockFace.UP, diamond));

        ItemStack[] partial = TestInventory.fullChestOf(Material.DIAMOND);
        partial[20] = new ItemStack(Material.DIAMOND, 63);
        assertTrue(access.hasRoomFor(containerIn(g, 2, Material.CHEST, InventoryType.CHEST, partial),
                BlockFace.UP, diamond), "กองเพชรที่ยังไม่เต็ม");

        ItemStack[] gap = TestInventory.fullChestOf(Material.DIRT);
        gap[26] = null;
        assertTrue(access.hasRoomFor(containerIn(g, 4, Material.CHEST, InventoryType.CHEST, gap),
                BlockFace.UP, diamond), "ช่องว่างช่องเดียวก็พอ");

        ItemStack[] otherPartial = TestInventory.fullChestOf(Material.DIRT);
        otherPartial[3] = new ItemStack(Material.DIRT, 10);
        assertFalse(access.hasRoomFor(containerIn(g, 6, Material.CHEST, InventoryType.CHEST, otherPartial),
                BlockFace.UP, diamond), "กองดินที่ยังไม่เต็มไม่ใช่ที่สำหรับเพชร");
    }

    @Test
    void aStorageUnitAlwaysHasRoomBecauseItsDisplayInventorySaysNothingAboutCapacity() {
        // storage unit วาดสต๊าคโชว์ค้างไว้ — ถ้าตัดสินจากช่องที่เห็น อาจดูเหมือนเต็มทั้งที่ยังรับได้อีกมาก
        GridWorld g = new GridWorld();
        Location unit = containerIn(g, 0, Material.CHEST, InventoryType.CHEST,
                TestInventory.fullChestOf(Material.DIAMOND));
        ContainerAccess access = accessWith(new FakeOwner(unit, BigInteger.valueOf(5000)));

        assertTrue(access.hasRoomFor(unit, BlockFace.UP, new ItemStack(Material.DIAMOND, 1)));
    }

    @Test
    void anUnusableOrRefusingDestinationHasNoRoom() {
        GridWorld g = new GridWorld();
        ContainerAccess access = accessAllowingEverything();

        Location chest = containerIn(g, 0, Material.CHEST, InventoryType.CHEST, new ItemStack[27]);
        access.distrust(chest);
        assertFalse(access.hasRoomFor(chest, BlockFace.UP, new ItemStack(Material.DIAMOND, 1)), "ขึ้นบัญชีดำแล้ว");

        Location shulker = containerIn(g, 2, Material.SHULKER_BOX, InventoryType.SHULKER_BOX, new ItemStack[27]);
        assertFalse(access.hasRoomFor(shulker, BlockFace.UP, new ItemStack(Material.SHULKER_BOX, 1)),
                "shulker ซ้อน shulker");
        assertTrue(access.hasRoomFor(shulker, BlockFace.UP, new ItemStack(Material.DIRT, 1)));

        Block stone = g.block(4, 64, 0);
        when(stone.getType()).thenReturn(Material.STONE);
        when(stone.getState()).thenReturn(mock(BlockState.class));
        assertFalse(access.hasRoomFor(g.loc(4, 64, 0), BlockFace.UP, new ItemStack(Material.DIRT, 1)), "ไม่ใช่กล่อง");
    }

    @Test
    void aDestinationThatCannotBeReadIsAssumedToHaveRoom() {
        // ไม่รู้ = ทำแบบเดิม (เฟส insert ยังรับมือได้) — ห้ามเดาว่าเต็มแล้วข้ามชนิดนี้ไปเฉย ๆ
        GridWorld g = new GridWorld();
        ContainerAccess access = accessAllowingEverything();
        Location chest = containerIn(g, 0, Material.CHEST, InventoryType.CHEST, new ItemStack[27]);
        Inventory inv = access.inventoryAt(chest);
        when(inv.getStorageContents()).thenThrow(new IllegalStateException("chunk unloaded"));

        assertTrue(access.hasRoomFor(chest, BlockFace.UP, new ItemStack(Material.DIRT, 1)));
    }

    @Test
    void aFurnaceIsJudgedByItsSlotRulesNotByItsEmptySlots() {
        GridWorld g = new GridWorld();
        ContainerAccess access = accessAllowingEverything();
        Location furnace = containerIn(g, 0, Material.FURNACE, InventoryType.FURNACE,
                new ItemStack(Material.RAW_IRON, 64), null, null);

        assertFalse(access.hasRoomFor(furnace, BlockFace.UP, new ItemStack(Material.RAW_IRON, 1)),
                "ช่องวัตถุดิบเต็ม — อีกสองช่องที่ว่างไม่ใช่ที่สำหรับแร่");
        assertTrue(access.hasRoomFor(furnace, BlockFace.NORTH, new ItemStack(Material.COAL, 1)), "ช่องเชื้อเพลิงยังว่าง");
        assertFalse(access.hasRoomFor(furnace, BlockFace.NORTH, new ItemStack(Material.RAW_IRON, 1)));
    }

    @Test
    void insertIntoAFurnacePutsItemsOnlyWhereAHopperWould() {
        GridWorld g = new GridWorld();
        ContainerAccess access = accessAllowingEverything();
        Location furnace = containerIn(g, 0, Material.FURNACE, InventoryType.FURNACE,
                new ItemStack(Material.RAW_IRON, 60), null, null);
        Inventory inv = access.inventoryAt(furnace);

        int left = access.insert(furnace, inv, BlockFace.UP, new ItemStack(Material.RAW_IRON, 1), 10);

        assertEquals(6, left, "เข้าได้แค่ 4 ที่เหลือต้องกลับไปให้ผู้เรียก");
        assertEquals(64, inv.getItem(0).getAmount());
        assertNull(inv.getItem(1), "ห้ามล้นลงช่องเชื้อเพลิง");
        assertNull(inv.getItem(2), "ห้ามล้นลงช่องผลลัพธ์");
        verify(inv, never()).addItem(any(ItemStack[].class));
    }

    @Test
    void insertIntoAnOrdinaryChestStillUsesAddItem() {
        GridWorld g = new GridWorld();
        ContainerAccess access = accessAllowingEverything();
        Location chest = containerIn(g, 0, Material.CHEST, InventoryType.CHEST, new ItemStack[27]);
        Inventory inv = access.inventoryAt(chest);

        assertEquals(0, access.insert(chest, inv, BlockFace.UP, new ItemStack(Material.ENDER_PEARL, 1), 40));

        verify(inv).addItem(any(ItemStack[].class));
        assertEquals(16, inv.getItem(0).getAmount(), "ยังหั่นกองตามขนาดกองของไอเทมเหมือนเดิม");
        assertEquals(40, TestInventory.count(inv, Material.ENDER_PEARL));
    }

    @Test
    void layoutComesFromTheInventoryTypeThenFromTheBlock() {
        GridWorld g = new GridWorld();
        ContainerAccess access = accessAllowingEverything();
        Location furnace = containerIn(g, 0, Material.SMOKER, InventoryType.SMOKER, new ItemStack[3]);
        Location chest = containerIn(g, 2, Material.CHEST, InventoryType.CHEST, new ItemStack[27]);
        // inventory บอกชนิดไม่ได้ แต่บล็อกเป็นแท่นปรุงยา -> ใช้ชนิดบล็อก (เผื่อเซิร์ฟที่ map type ไม่ครบ)
        Location odd = containerIn(g, 4, Material.BREWING_STAND, InventoryType.CHEST, new ItemStack[5]);

        assertEquals(SlotRules.Kind.FURNACE, access.layoutOf(furnace, access.inventoryAt(furnace)).kind());
        assertEquals(SlotRules.Kind.GENERIC, access.layoutOf(chest, access.inventoryAt(chest)).kind());
        assertEquals(SlotRules.Kind.BREWING, access.layoutOf(odd, access.inventoryAt(odd)).kind());
    }

    // ------------------------------------------------------------------
    // crafter: อ่านช่องที่ผู้เล่นปิดไว้ (reflection — API 1.20.1 ไม่มี org.bukkit.block.Crafter)
    // ------------------------------------------------------------------

    /** หน้าตาเดียวกับ {@code org.bukkit.block.Crafter#isSlotDisabled} */
    public interface FakeCrafter {
        boolean isSlotDisabled(int slot);
    }

    @Test
    void crafterDisabledSlotsAreReadThroughTheGivenMethod() throws Exception {
        Method method = FakeCrafter.class.getMethod("isSlotDisabled", int.class);
        FakeCrafter state = slot -> slot == 1 || slot == 7;

        boolean[] disabled = ContainerAccess.disabledSlots(state, FakeCrafter.class, method);

        assertNotNull(disabled);
        assertEquals(9, disabled.length);
        assertTrue(disabled[1]);
        assertTrue(disabled[7]);
        assertFalse(disabled[0]);
        assertFalse(disabled[8]);
    }

    @Test
    void aCrafterStateThatCannotBeReadGivesNoAnswerInsteadOfAGuess() throws Exception {
        // null = "รับอะไรไม่ได้เลย" — ถ้าเดาว่าเปิดทุกช่องแล้วยัดของลงช่องที่ปิด vanilla จะเปิดช่องนั้นคืน
        Method method = FakeCrafter.class.getMethod("isSlotDisabled", int.class);
        assertNull(ContainerAccess.disabledSlots(mock(BlockState.class), FakeCrafter.class, method),
                "state ไม่ใช่ crafter");
        assertNull(ContainerAccess.disabledSlots(null, FakeCrafter.class, method));
        assertNull(ContainerAccess.disabledSlots((FakeCrafter) slot -> {
            throw new IllegalStateException("boom");
        }, FakeCrafter.class, method), "อ่านแล้วพัง");

        // เซิร์ฟเวอร์ที่ไม่มี crafter API (และ classpath ของเทสต์ = 1.20.1)
        Block block = mock(Block.class);
        when(block.getState()).thenReturn(mock(BlockState.class));
        assertNull(ContainerAccess.crafterDisabledSlots(block));
        assertNull(ContainerAccess.crafterDisabledSlots(null));
    }

    // ------------------------------------------------------------------
    // stateOf: getState(false) ของ Paper เมื่อมี ไม่งั้น getState() เดิม
    // ------------------------------------------------------------------

    /** Block ที่มี getState(boolean) แบบ Paper/Folia — API 1.20.1 ของเทสต์ไม่มีเมธอดนี้ */
    public interface PaperLikeBlock extends Block {
        BlockState getState(boolean useSnapshot);
    }

    private static MethodHandle paperGetState() throws Exception {
        return MethodHandles.lookup()
                .findVirtual(PaperLikeBlock.class, "getState", MethodType.methodType(BlockState.class, boolean.class))
                .asType(MethodType.methodType(BlockState.class, Block.class, boolean.class));
    }

    @Test
    void stateOfFallsBackToGetStateWhenTheServerHasNoSnapshotFreeOverload() {
        Block block = mock(Block.class);
        BlockState snapshot = mock(BlockState.class);
        when(block.getState()).thenReturn(snapshot);

        assertSame(snapshot, ContainerAccess.stateOf(block), "Spigot / เทสต์: ไม่มี getState(boolean) -> ทางเดิม");
    }

    @Test
    void stateOfAsksForALiveStateWhenTheServerCan() throws Exception {
        PaperLikeBlock block = mock(PaperLikeBlock.class);
        BlockState live = mock(BlockState.class);
        when(block.getState(false)).thenReturn(live);

        assertSame(live, ContainerAccess.stateOf(block, paperGetState()));
        verify(block, never()).getState(); // ไม่ก๊อป tile entity เลย
    }

    @Test
    void stateOfFallsBackWhenTheFastPathFails() throws Exception {
        BlockState snapshot = mock(BlockState.class);

        Block plain = mock(Block.class); // ไม่ใช่ PaperLikeBlock -> handle เรียกไม่ได้
        when(plain.getState()).thenReturn(snapshot);
        assertSame(snapshot, ContainerAccess.stateOf(plain, paperGetState()));

        PaperLikeBlock broken = mock(PaperLikeBlock.class);
        when(broken.getState(false)).thenThrow(new IllegalStateException("boom"));
        when(broken.getState()).thenReturn(snapshot);
        assertSame(snapshot, ContainerAccess.stateOf(broken, paperGetState()));
    }
}
