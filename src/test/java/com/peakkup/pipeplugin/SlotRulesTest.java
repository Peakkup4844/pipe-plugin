package com.peakkup.pipeplugin;

import org.bukkit.Material;
import org.bukkit.block.BlockFace;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * เทสต์กฎช่องของเตา / แท่นปรุงยา / crafter ({@link SlotRules}) — ต้องตรงกับ hopper ใน vanilla
 *
 * <p>ทุกข้อที่นี่คือบั๊กจริงของทางเดิม (addItem + ดูดทุกช่อง): แร่ล้นลงช่องเชื้อเพลิง/ผลลัพธ์จนเตาหยุด,
 * ถ่านลงช่องวัตถุดิบ, ของอะไรก็ได้ลงช่องขวด, และ crafter ถูกยัดช่องที่ผู้เล่นปิดไว้จนผังสูตรพัง
 * (vanilla เปิดช่องที่ปิดคืนทันทีเมื่อมีของถูกวางลงไป)
 *
 * <p>เตา: 0 = วัตถุดิบ, 1 = เชื้อเพลิง, 2 = ผลลัพธ์ — แท่นปรุงยา: 0-2 = ขวด, 3 = วัตถุดิบ, 4 = blaze powder
 */
class SlotRulesTest {

    @BeforeAll
    static void bukkit() {
        BukkitStub.install(); // การรวมกองเทียบด้วย isSimilar ซึ่งต้องมี ItemFactory
    }

    private static final SlotRules.Layout FURNACE = SlotRules.Layout.of(SlotRules.Kind.FURNACE);
    private static final SlotRules.Layout BREWING = SlotRules.Layout.of(SlotRules.Kind.BREWING);

    private static final BlockFace[] SIDES = {BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST};

    private static ItemStack item(Material type, int amount) {
        return new ItemStack(type, amount);
    }

    /** crafter ที่ช่องในรายการถูกปิดไว้ */
    private static SlotRules.Layout crafter(int... disabledSlots) {
        boolean[] disabled = new boolean[SlotRules.CRAFTER_SLOTS];
        for (int slot : disabledSlots) {
            disabled[slot] = true;
        }
        return new SlotRules.Layout(SlotRules.Kind.CRAFTER, disabled);
    }

    /** แผนใส่ของ type จำนวน amount ผ่านด้าน face (เพดานกองตามของจริง: ไอเทม ≤ 64) */
    private static int[] insert(SlotRules.Layout layout, BlockFace face, Material type, int amount,
                                ItemStack... contents) {
        ItemStack proto = item(type, 1);
        return SlotRules.planInsert(layout, face, proto, amount, contents, Math.min(64, proto.getMaxStackSize()));
    }

    private static int[] giveBack(SlotRules.Layout layout, Material type, int amount, ItemStack... contents) {
        ItemStack proto = item(type, 1);
        return SlotRules.planReturn(layout, proto, amount, contents, Math.min(64, proto.getMaxStackSize()));
    }

    private static ItemStack[] empty(int size) {
        return new ItemStack[size];
    }

    // ------------------------------------------------------------------
    // จำแนกชนิด (ด้วยชื่อ — CRAFTER ไม่มีใน API 1.20.1)
    // ------------------------------------------------------------------

    @Test
    void inventoryTypesAreClassifiedByName() {
        assertEquals(SlotRules.Kind.FURNACE, SlotRules.kindOf(InventoryType.FURNACE));
        assertEquals(SlotRules.Kind.FURNACE, SlotRules.kindOf(InventoryType.SMOKER));
        assertEquals(SlotRules.Kind.FURNACE, SlotRules.kindOf(InventoryType.BLAST_FURNACE));
        assertEquals(SlotRules.Kind.BREWING, SlotRules.kindOf(InventoryType.BREWING));
        assertEquals(SlotRules.Kind.CRAFTER, SlotRules.kindOfInventory("CRAFTER"));
        for (InventoryType generic : new InventoryType[]{InventoryType.CHEST, InventoryType.BARREL,
                InventoryType.HOPPER, InventoryType.DROPPER, InventoryType.DISPENSER,
                InventoryType.SHULKER_BOX, InventoryType.WORKBENCH}) {
            assertEquals(SlotRules.Kind.GENERIC, SlotRules.kindOf(generic), generic + " ต้องใช้ทางเดิม");
        }
        assertEquals(SlotRules.Kind.GENERIC, SlotRules.kindOf((InventoryType) null));
    }

    @Test
    void blockMaterialsAreClassifiedByName() {
        assertEquals(SlotRules.Kind.FURNACE, SlotRules.kindOf(Material.FURNACE));
        assertEquals(SlotRules.Kind.FURNACE, SlotRules.kindOf(Material.SMOKER));
        assertEquals(SlotRules.Kind.FURNACE, SlotRules.kindOf(Material.BLAST_FURNACE));
        assertEquals(SlotRules.Kind.BREWING, SlotRules.kindOf(Material.BREWING_STAND));
        assertEquals(SlotRules.Kind.CRAFTER, SlotRules.kindOfBlock("CRAFTER"));
        assertEquals(SlotRules.Kind.GENERIC, SlotRules.kindOf(Material.CHEST));
        assertEquals(SlotRules.Kind.GENERIC, SlotRules.kindOf(Material.HOPPER));
        assertEquals(SlotRules.Kind.GENERIC, SlotRules.kindOf(Material.SHULKER_BOX));
        assertEquals(SlotRules.Kind.GENERIC, SlotRules.kindOf((Material) null));
    }

    // ------------------------------------------------------------------
    // เตา — ใส่
    // ------------------------------------------------------------------

    @Test
    void furnaceFedFromTheTopFillsOnlyTheInputSlot() {
        assertArrayEquals(new int[]{4, 0, 0},
                insert(FURNACE, BlockFace.UP, Material.RAW_IRON, 10, item(Material.RAW_IRON, 60), null, null),
                "ช่องวัตถุดิบรับได้อีก 4 — ที่เหลือต้องค้างต้นทาง ไม่ล้นลงช่องอื่น");
    }

    @Test
    void aFullInputSlotNeverOverflowsIntoFuelOrResult() {
        // บั๊กเดิม: addItem ยัดแร่ที่เหลือลงช่องเชื้อเพลิงแล้วช่องผลลัพธ์ เตาหยุดทำงาน
        ItemStack[] furnace = {item(Material.RAW_IRON, 64), null, null};
        assertEquals(0, SlotRules.total(insert(FURNACE, BlockFace.UP, Material.RAW_IRON, 32, furnace)));
        for (BlockFace side : SIDES) {
            assertEquals(0, SlotRules.total(insert(FURNACE, side, Material.RAW_IRON, 32, furnace)),
                    "แร่ไม่ใช่เชื้อเพลิง -> เข้าทาง " + side + " ไม่ได้");
        }
    }

    @Test
    void fuelFromTheSideOrBelowGoesToTheFuelSlot() {
        for (BlockFace face : new BlockFace[]{BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST,
                BlockFace.WEST, BlockFace.DOWN}) {
            assertArrayEquals(new int[]{0, 10, 0}, insert(FURNACE, face, Material.COAL, 10, empty(3)),
                    "ถ่านเข้าทาง " + face + " ต้องลงช่องเชื้อเพลิง");
        }
        // จากด้านบน vanilla ก็ใส่ลงช่องวัตถุดิบ (hopper บนเตาทำแบบนี้)
        assertArrayEquals(new int[]{10, 0, 0}, insert(FURNACE, BlockFace.UP, Material.COAL, 10, empty(3)));
    }

    @Test
    void anythingThatIsNotFuelIsRefusedFromTheSide() {
        assertEquals(0, SlotRules.total(insert(FURNACE, BlockFace.NORTH, Material.DIRT, 5, empty(3))));
        assertEquals(0, SlotRules.total(insert(FURNACE, BlockFace.DOWN, Material.IRON_INGOT, 5, empty(3))));
    }

    @Test
    void onlyOneEmptyBucketFitsTheFuelSlot() {
        // vanilla: ถังเปล่าลงช่องเชื้อเพลิงได้เมื่อช่องนั้นยังไม่มีถัง (ใช้ตากฟองน้ำเปียก)
        assertArrayEquals(new int[]{0, 1, 0}, insert(FURNACE, BlockFace.EAST, Material.BUCKET, 3, empty(3)));
        assertEquals(0, SlotRules.total(insert(FURNACE, BlockFace.EAST, Material.BUCKET, 3,
                null, item(Material.BUCKET, 1), null)), "มีถังอยู่แล้ว -> ห้ามเพิ่ม");
        assertEquals(0, SlotRules.total(insert(FURNACE, BlockFace.EAST, Material.BUCKET, 3,
                null, item(Material.COAL, 5), null)), "ช่องมีถ่าน -> รวมกองกับถังไม่ได้");
    }

    @Test
    void aLavaBucketIsFuelButDoesNotStack() {
        assertArrayEquals(new int[]{0, 1, 0}, insert(FURNACE, BlockFace.WEST, Material.LAVA_BUCKET, 2, empty(3)));
    }

    @Test
    void theResultSlotNeverReceivesAnything() {
        ItemStack[] furnace = {null, null, item(Material.IRON_INGOT, 10)};
        for (BlockFace face : BlockFace.values()) {
            int[] plan = insert(FURNACE, face, Material.IRON_INGOT, 5, furnace.clone());
            assertEquals(0, plan[2], "ช่องผลลัพธ์ต้องไม่ได้ของ (เข้าทาง " + face + ")");
        }
    }

    @Test
    void aFurnaceWithAnUnknownEntryFaceAcceptsNothing() {
        assertEquals(0, SlotRules.total(insert(FURNACE, null, Material.COAL, 5, empty(3))));
    }

    @Test
    void smokersAndBlastFurnacesUseTheSameRules() {
        assertEquals(SlotRules.Kind.FURNACE, SlotRules.kindOf(InventoryType.SMOKER));
        assertFalse(SlotRules.canEnter(Material.BLAST_FURNACE, BlockFace.NORTH, item(Material.IRON_ORE, 1)));
        assertTrue(SlotRules.canEnter(Material.SMOKER, BlockFace.NORTH, item(Material.CHARCOAL, 1)));
        assertTrue(SlotRules.canEnter(Material.SMOKER, BlockFace.UP, item(Material.BEEF, 1)));
    }

    // ------------------------------------------------------------------
    // เตา — ดูด (sticky piston ดูดแบบ hopper ใต้เตาเสมอ)
    // ------------------------------------------------------------------

    @Test
    void aFurnaceGivesUpOnlyItsResultsAndBuckets() {
        assertArrayEquals(new int[]{2, 1}, SlotRules.extractOrder(SlotRules.Kind.FURNACE),
                "ผลลัพธ์ก่อน แล้วค่อยถังในช่องเชื้อเพลิง — ลำดับเดียวกับ hopper ใต้เตา");
        assertTrue(SlotRules.canExtract(SlotRules.Kind.FURNACE, 2, item(Material.IRON_INGOT, 1)));
        assertTrue(SlotRules.canExtract(SlotRules.Kind.FURNACE, 1, item(Material.BUCKET, 1)));
        assertTrue(SlotRules.canExtract(SlotRules.Kind.FURNACE, 1, item(Material.WATER_BUCKET, 1)));
        assertFalse(SlotRules.canExtract(SlotRules.Kind.FURNACE, 1, item(Material.COAL, 1)), "ถ่านที่รอเผาห้ามแตะ");
        assertFalse(SlotRules.canExtract(SlotRules.Kind.FURNACE, 1, item(Material.LAVA_BUCKET, 1)));
        assertFalse(SlotRules.canExtract(SlotRules.Kind.FURNACE, 0, item(Material.RAW_IRON, 1)), "ของดิบห้ามแตะ");
    }

    @Test
    void removalFromAFurnaceIsLimitedToTheSlotsThatItemMayLeaveFrom() {
        assertArrayEquals(new int[]{2},
                SlotRules.removableSlots(SlotRules.Kind.FURNACE, item(Material.IRON_INGOT, 1)),
                "เหล็กที่บังเอิญอยู่ช่องวัตถุดิบต้องไม่ถูกดูดไปด้วย");
        assertArrayEquals(new int[]{2, 1},
                SlotRules.removableSlots(SlotRules.Kind.FURNACE, item(Material.BUCKET, 1)));
        assertNull(SlotRules.removableSlots(SlotRules.Kind.GENERIC, item(Material.DIRT, 1)), "กล่องทั่วไป = ทุกช่อง");
        assertNull(SlotRules.removableSlots(SlotRules.Kind.CRAFTER, item(Material.DIRT, 1)), "crafter = ทุกช่อง");
    }

    // ------------------------------------------------------------------
    // แท่นปรุงยา — ใส่
    // ------------------------------------------------------------------

    @Test
    void aBrewingStandFedFromTheTopOnlyTakesIngredients() {
        assertArrayEquals(new int[]{0, 0, 0, 5, 0},
                insert(BREWING, BlockFace.UP, Material.NETHER_WART, 5, empty(5)));
        assertArrayEquals(new int[]{0, 0, 0, 2, 0},
                insert(BREWING, BlockFace.UP, Material.BLAZE_POWDER, 2, empty(5)),
                "blaze powder จากด้านบน = วัตถุดิบ (ยาแรง) ไม่ใช่เชื้อเพลิง");
        assertEquals(0, SlotRules.total(insert(BREWING, BlockFace.UP, Material.POTION, 1, empty(5))));
        assertEquals(0, SlotRules.total(insert(BREWING, BlockFace.UP, Material.GLASS_BOTTLE, 3, empty(5))));
    }

    @Test
    void aBrewingStandFedFromBelowTakesBottlesAndIngredients() {
        assertArrayEquals(new int[]{1, 1, 1, 0, 0},
                insert(BREWING, BlockFace.DOWN, Material.GLASS_BOTTLE, 5, empty(5)),
                "ขวดลงช่องขวดช่องละใบ ไม่ลงช่องวัตถุดิบ");
        assertArrayEquals(new int[]{0, 0, 0, 4, 0},
                insert(BREWING, BlockFace.DOWN, Material.REDSTONE, 4, empty(5)));
        assertArrayEquals(new int[]{0, 0, 0, 3, 0},
                insert(BREWING, BlockFace.DOWN, Material.BLAZE_POWDER, 3, empty(5)),
                "ด้านล่างไม่มีช่องเชื้อเพลิง");
    }

    @Test
    void aBrewingStandFedFromTheSideTakesBottlesAndBlazePowder() {
        for (BlockFace side : SIDES) {
            assertArrayEquals(new int[]{1, 1, 1, 0, 0},
                    insert(BREWING, side, Material.GLASS_BOTTLE, 5, empty(5)));
            assertArrayEquals(new int[]{0, 0, 0, 0, 5},
                    insert(BREWING, side, Material.BLAZE_POWDER, 5, empty(5)),
                    "ด้านข้าง = ช่องเชื้อเพลิง");
            assertEquals(0, SlotRules.total(insert(BREWING, side, Material.NETHER_WART, 5, empty(5))),
                    "ด้านข้างไม่มีช่องวัตถุดิบ");
        }
    }

    @Test
    void eachBottleSlotTakesOneItemAndOnlyWhenEmpty() {
        int[] plan = insert(BREWING, BlockFace.NORTH, Material.GLASS_BOTTLE, 3,
                item(Material.POTION, 1), null, item(Material.GLASS_BOTTLE, 1), null, null);
        assertArrayEquals(new int[]{0, 1, 0, 0, 0}, plan, "ช่องที่มีขวดอยู่แล้ว (แม้ชนิดเดียวกัน) ห้ามเติม");
    }

    @Test
    void anythingElseIsRefusedThroughEveryFace() {
        for (BlockFace face : BlockFace.values()) {
            assertEquals(0, SlotRules.total(insert(BREWING, face, Material.DIRT, 5, empty(5))),
                    "ดินเข้าแท่นปรุงยาไม่ได้ทุกด้าน (" + face + ")");
        }
    }

    // ------------------------------------------------------------------
    // แท่นปรุงยา — ดูด
    // ------------------------------------------------------------------

    @Test
    void aBrewingStandGivesUpItsBottlesAndALeftoverGlassBottle() {
        assertArrayEquals(new int[]{0, 1, 2, 3}, SlotRules.extractOrder(SlotRules.Kind.BREWING));
        for (int slot = 0; slot <= 2; slot++) {
            assertTrue(SlotRules.canExtract(SlotRules.Kind.BREWING, slot, item(Material.POTION, 1)));
        }
        assertTrue(SlotRules.canExtract(SlotRules.Kind.BREWING, 3, item(Material.GLASS_BOTTLE, 1)),
                "ขวดเปล่าที่ dragon's breath เหลือทิ้งในช่องวัตถุดิบ");
        assertFalse(SlotRules.canExtract(SlotRules.Kind.BREWING, 3, item(Material.NETHER_WART, 1)));
        assertFalse(SlotRules.canExtract(SlotRules.Kind.BREWING, 4, item(Material.BLAZE_POWDER, 1)));
        assertArrayEquals(new int[]{0, 1, 2},
                SlotRules.removableSlots(SlotRules.Kind.BREWING, item(Material.POTION, 1)));
    }

    // ------------------------------------------------------------------
    // วัตถุดิบปรุงยา — resolve ตอน runtime
    // ------------------------------------------------------------------

    @Test
    void everyPre121IngredientResolvesAndIsAccepted() {
        for (String name : SlotRules.INGREDIENT_NAMES) {
            Material m = Material.getMaterial(name);
            assertNotNull(m, name + " ต้องมีในทุกเวอร์ชันที่รองรับ");
            assertTrue(SlotRules.isBrewingIngredient(m), name);
        }
        assertFalse(SlotRules.isBrewingIngredient(Material.DIRT));
        assertFalse(SlotRules.isBrewingIngredient(Material.GLASS_BOTTLE));
    }

    @Test
    void the121IngredientsNeedA121OnlyItemToExistOnTheServer() {
        // classpath ของเทสต์คือ API 1.20.1: ไม่มี marker แต่มี STONE/SLIME_BLOCK/COBWEB เป็นบล็อกมานานแล้ว
        // ถ้ารับตามชื่อเฉย ๆ หินจะลงช่องวัตถุดิบบนเซิร์ฟ 1.20.x ทั้งที่ไม่มีสูตร แล้วค้างอยู่อย่างนั้น
        assertNull(Material.getMaterial(SlotRules.INGREDIENTS_1_21_MARKER), "สมมติฐานของเทสต์: API 1.20.1");
        // BREEZE_ROD ใช้เป็น marker ไม่ได้: บน 1.20.5/1.20.6 มันอยู่ใน Material เป็นไอเทมทดลองแม้สูตรยาชุดนี้จะปิดอยู่
        org.junit.jupiter.api.Assertions.assertNotEquals("BREEZE_ROD", SlotRules.INGREDIENTS_1_21_MARKER);
        assertFalse(SlotRules.isBrewingIngredient(Material.STONE));
        assertFalse(SlotRules.isBrewingIngredient(Material.SLIME_BLOCK));
        assertFalse(SlotRules.isBrewingIngredient(Material.COBWEB));
        assertEquals(0, SlotRules.total(insert(BREWING, BlockFace.UP, Material.STONE, 5, empty(5))));
    }

    @Test
    void namesTheServerDoesNotKnowAreSkipped() {
        Set<Material> withoutMarker = SlotRules.brewingIngredients(
                new String[]{"SUGAR", "NOT_A_REAL_ITEM"}, "NOT_A_REAL_ITEM", new String[]{"STONE"});
        assertEquals(EnumSet.of(Material.SUGAR), withoutMarker, "ชื่อที่ไม่มีถูกข้าม และชุด gated ต้องไม่ถูกรับ");

        Set<Material> withMarker = SlotRules.brewingIngredients(
                new String[]{"SUGAR", "NOT_A_REAL_ITEM"}, "SUGAR", new String[]{"STONE", "ALSO_NOT_REAL"});
        assertEquals(EnumSet.of(Material.SUGAR, Material.STONE), withMarker, "มี marker -> รับชุด gated ที่ resolve ได้");
    }

    // ------------------------------------------------------------------
    // crafter
    // ------------------------------------------------------------------

    @Test
    void aCrafterSpreadsItemsAcrossTheGridLikeAHopper() {
        assertArrayEquals(new int[]{1, 1, 1, 1, 1, 1, 1, 1, 1},
                insert(crafter(), BlockFace.UP, Material.DIAMOND, 9, empty(9)));
        assertArrayEquals(new int[]{2, 1, 1, 1, 1, 1, 1, 1, 1},
                insert(crafter(), BlockFace.UP, Material.DIAMOND, 10, empty(9)),
                "ครบรอบแล้วเริ่มชั้นที่สองจากช่องแรก");
        assertArrayEquals(new int[]{2, 2, 2, 2, 2, 2, 2, 2, 2},
                insert(crafter(), BlockFace.UP, Material.DIAMOND, 18, empty(9)));
    }

    @Test
    void aCrafterNeverPutsAnythingIntoADisabledSlot() {
        assertArrayEquals(new int[]{2, 0, 2, 2, 0, 2, 2, 2, 2},
                insert(crafter(1, 4), BlockFace.NORTH, Material.DIAMOND, 14, empty(9)),
                "ช่อง 1 และ 4 ถูกปิด — ถ้าวางลงไป vanilla จะเปิดช่องคืน = ผังสูตรพัง");
        assertEquals(0, SlotRules.total(insert(crafter(0, 1, 2, 3, 4, 5, 6, 7, 8), BlockFace.UP,
                Material.DIAMOND, 5, empty(9))), "ปิดทุกช่อง = รับไม่ได้เลย");
    }

    @Test
    void aCrafterWhoseDisabledSlotsCannotBeReadAcceptsNothing() {
        SlotRules.Layout unreadable = new SlotRules.Layout(SlotRules.Kind.CRAFTER, null);
        assertEquals(0, SlotRules.total(insert(unreadable, BlockFace.UP, Material.DIAMOND, 5, empty(9))));
        assertFalse(SlotRules.fits(unreadable, BlockFace.UP, item(Material.DIAMOND, 1), empty(9), 64));
    }

    @Test
    void aCrafterSkipsFullSlotsAndSlotsHoldingSomethingElse() {
        int[] plan = insert(crafter(), BlockFace.UP, Material.DIAMOND, 1,
                item(Material.DIAMOND, 64), item(Material.DIRT, 5), null, null, null, null, null, null, null);
        assertArrayEquals(new int[]{0, 0, 1, 0, 0, 0, 0, 0, 0}, plan);
    }

    @Test
    void aCrafterTopsUpTheSmallestStackFirst() {
        // vanilla smallerStackExist: ช่องที่มีของ จะไม่ได้ของเพิ่มถ้าช่องถัดไป (ที่เปิดอยู่) มีน้อยกว่า
        int[] plan = insert(crafter(3, 4, 5, 6, 7, 8), BlockFace.UP, Material.DIAMOND, 1,
                item(Material.DIAMOND, 2), item(Material.DIAMOND, 1), item(Material.DIAMOND, 2),
                null, null, null, null, null, null);
        assertArrayEquals(new int[]{0, 1, 0, 0, 0, 0, 0, 0, 0}, plan);
    }

    @Test
    void aCrafterAcceptsFromEveryFace() {
        int[] fromTop = insert(crafter(2), BlockFace.UP, Material.DIAMOND, 5, empty(9));
        for (BlockFace face : new BlockFace[]{BlockFace.DOWN, BlockFace.NORTH, BlockFace.EAST, null}) {
            assertArrayEquals(fromTop, insert(crafter(2), face, Material.DIAMOND, 5, empty(9)), String.valueOf(face));
        }
    }

    // ------------------------------------------------------------------
    // คัดจาก Material + ด้านล้วน ๆ (ฝั่งต้นทาง — §4.1f)
    // ------------------------------------------------------------------

    @Test
    void theMaterialOnlyFilterKnowsWhichItemsCanEnterAFurnaceThroughEachFace() {
        assertTrue(SlotRules.canEnter(Material.FURNACE, BlockFace.UP, item(Material.DIRT, 1)), "ด้านบน = ช่องวัตถุดิบ");
        for (BlockFace face : new BlockFace[]{BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST,
                BlockFace.WEST, BlockFace.DOWN}) {
            assertTrue(SlotRules.canEnter(Material.FURNACE, face, item(Material.COAL, 1)));
            assertTrue(SlotRules.canEnter(Material.FURNACE, face, item(Material.LAVA_BUCKET, 1)));
            assertTrue(SlotRules.canEnter(Material.FURNACE, face, item(Material.BUCKET, 1)),
                    "ไม่รู้ว่าช่องมีถังหรือยัง -> ให้ผ่าน แล้วให้ด่านที่อ่านช่องได้ตัดสิน");
            assertFalse(SlotRules.canEnter(Material.FURNACE, face, item(Material.RAW_IRON, 1)));
        }
        assertTrue(SlotRules.canEnter(Material.FURNACE, null, item(Material.DIRT, 1)),
                "ไม่รู้ด้าน = มีด้านไหนรับได้ไหม (ด้านบนรับ)");
    }

    @Test
    void theMaterialOnlyFilterKnowsWhichItemsCanEnterABrewingStandThroughEachFace() {
        assertTrue(SlotRules.canEnter(Material.BREWING_STAND, BlockFace.UP, item(Material.NETHER_WART, 1)));
        assertFalse(SlotRules.canEnter(Material.BREWING_STAND, BlockFace.UP, item(Material.POTION, 1)));
        assertTrue(SlotRules.canEnter(Material.BREWING_STAND, BlockFace.DOWN, item(Material.POTION, 1)));
        assertTrue(SlotRules.canEnter(Material.BREWING_STAND, BlockFace.DOWN, item(Material.SUGAR, 1)));
        assertTrue(SlotRules.canEnter(Material.BREWING_STAND, BlockFace.EAST, item(Material.SPLASH_POTION, 1)));
        assertTrue(SlotRules.canEnter(Material.BREWING_STAND, BlockFace.EAST, item(Material.BLAZE_POWDER, 1)));
        assertFalse(SlotRules.canEnter(Material.BREWING_STAND, BlockFace.EAST, item(Material.NETHER_WART, 1)));
        assertFalse(SlotRules.canEnter(Material.BREWING_STAND, null, item(Material.DIRT, 1)),
                "ดินเข้าไม่ได้ทุกด้าน จึงตัดได้แม้ไม่รู้ด้าน");
        assertTrue(SlotRules.canEnter(Material.BREWING_STAND, null, item(Material.LINGERING_POTION, 1)));
    }

    @Test
    void crafterAndOrdinaryContainersPassTheMaterialOnlyFilter() {
        // crafter ต้องรู้ว่าช่องไหนถูกปิด ซึ่งดูจาก Material ไม่ได้ -> ปล่อยให้ด่านที่อ่านกล่องได้ตัดสิน
        assertTrue(SlotRules.canEnter(SlotRules.Kind.CRAFTER, BlockFace.UP, item(Material.DIRT, 1)));
        assertTrue(SlotRules.canEnter(Material.CHEST, BlockFace.NORTH, item(Material.DIRT, 1)));
        assertTrue(SlotRules.canEnter(Material.BARREL, BlockFace.DOWN, item(Material.POTION, 1)));
        assertTrue(SlotRules.canEnter(Material.HOPPER, null, item(Material.RAW_IRON, 1)));
    }

    // ------------------------------------------------------------------
    // คืนของเข้าต้นทาง (ส่วนที่คืนช่องเดิมไม่ได้)
    // ------------------------------------------------------------------

    @Test
    void furnaceResultsGoBackOnlyIntoTheResultSlot() {
        assertArrayEquals(new int[]{0, 0, 7},
                giveBack(FURNACE, Material.IRON_INGOT, 7, item(Material.RAW_IRON, 5), item(Material.COAL, 3), null));
        assertArrayEquals(new int[]{0, 0, 4},
                giveBack(FURNACE, Material.IRON_INGOT, 7, null, null, item(Material.IRON_INGOT, 60)),
                "เติมช่องผลลัพธ์ได้ถึงเต็มกอง ที่เหลือ drop");
        assertEquals(0, SlotRules.total(giveBack(FURNACE, Material.IRON_INGOT, 7,
                null, null, item(Material.GOLD_INGOT, 3))), "ช่องผลลัพธ์มีของอื่น -> ห้ามลงช่องวัตถุดิบแทน");
    }

    @Test
    void bucketsGoBackOnlyIntoTheFuelSlot() {
        assertArrayEquals(new int[]{0, 1, 0}, giveBack(FURNACE, Material.BUCKET, 1, empty(3)));
        assertEquals(0, SlotRules.total(giveBack(FURNACE, Material.BUCKET, 1, null, item(Material.COAL, 3), null)),
                "ช่องเชื้อเพลิงมีถ่าน -> ห้ามไปขวางช่องผลลัพธ์");
    }

    @Test
    void bottlesGoBackOnlyIntoEmptyBottleSlots() {
        assertArrayEquals(new int[]{0, 1, 1, 0, 0}, giveBack(BREWING, Material.POTION, 2,
                item(Material.POTION, 1), null, null, item(Material.NETHER_WART, 1), item(Material.BLAZE_POWDER, 1)));
        assertArrayEquals(new int[]{1, 1, 1, 0, 0}, giveBack(BREWING, Material.GLASS_BOTTLE, 4, empty(5)),
                "ขวดเปล่าไม่ไปขวางช่องวัตถุดิบ");
        assertEquals(0, SlotRules.total(giveBack(BREWING, Material.NETHER_WART, 3, empty(5))));
    }

    @Test
    void aCrafterGetsItemsBackOnlyIntoSlotsThatAreStillOpen() {
        assertArrayEquals(new int[]{1, 0, 1, 1, 1, 1, 1, 1, 1},
                giveBack(crafter(1), Material.DIAMOND, 8, empty(9)));
        assertEquals(0, SlotRules.total(giveBack(new SlotRules.Layout(SlotRules.Kind.CRAFTER, null),
                Material.DIAMOND, 8, empty(9))), "อ่านช่องที่ปิดไม่ได้ -> ไม่วางคืนเลย (drop)");
    }
}
