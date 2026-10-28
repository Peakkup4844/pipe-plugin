package com.peakkup.pipeplugin;

import org.bukkit.block.BlockFace;

import java.util.ArrayList;
import java.util.List;

/**
 * ลำดับทิศสำหรับการเดินท่อ: เมื่อกำลังมุ่งหน้าทิศ heading
 * ลำดับความสำคัญคือ หน้า -> ซ้าย -> ขวา -> บน -> ล่าง (ไม่ย้อนกลับหลัง)
 * ใช้กำหนดว่าที่ทางแยกให้เลือกซ้ายก่อนขวา
 *
 * <p>มีสองรูปแบบที่ให้ผลเดียวกันเสมอ: เมธอด public คืน {@code List<BlockFace>} ใหม่ทุกครั้ง (ไว้อ่าน/เทสต์)
 * กับตาราง index ที่คำนวณครั้งเดียวตอนโหลดคลาส ({@link #FACES}, {@link #orderedIndex}) ซึ่ง
 * {@link PipeRouter} ใช้ทุกก้อนกระจกทุกชนิดไอเทม (เดิมสร้าง list ใหม่ทุกก้อน = ขยะต่อก้อนต่อชนิด)
 * ตารางถูก "ถอด" มาจากเมธอด public เองตอนโหลดคลาส สองแบบจึงเพี้ยนจากกันไม่ได้
 */
public final class Directions {

    private static final BlockFace[] HORIZONTAL = {
            BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST
    };

    /** ทิศหลัก 6 ทิศ เรียงตามเลข index ที่ route graph ใช้แทน BlockFace (ห้ามแก้ค่าในอาร์เรย์) */
    static final BlockFace[] FACES = {
            BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH,
            BlockFace.WEST, BlockFace.UP, BlockFace.DOWN
    };

    /** OPPOSITE[f] = index ของทิศตรงข้ามกับ f (ห้ามแก้ค่าในอาร์เรย์) */
    static final int[] OPPOSITE = new int[FACES.length];
    private static final int[][] ORDERED_INDEX = new int[FACES.length][];
    private static final int[][] ORDERED_WITH_BACK_INDEX = new int[FACES.length][];

    static {
        for (int f = 0; f < FACES.length; f++) {
            OPPOSITE[f] = index(FACES[f].getOppositeFace());
            ORDERED_INDEX[f] = indices(ordered(FACES[f]));
            ORDERED_WITH_BACK_INDEX[f] = indices(orderedWithBack(FACES[f]));
        }
    }

    private Directions() {
    }

    /** index ของทิศหลักใน {@link #FACES} หรือ -1 ถ้าไม่ใช่ 6 ทิศหลัก (เช่น NORTH_EAST / SELF) */
    static int index(BlockFace face) {
        for (int f = 0; f < FACES.length; f++) {
            if (FACES[f] == face) {
                return f;
            }
        }
        return -1;
    }

    private static int[] indices(List<BlockFace> faces) {
        int[] out = new int[faces.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = index(faces.get(i));
        }
        return out;
    }

    /** {@link #ordered} ในรูป index — อาร์เรย์ใช้ร่วมกันทั้งโปรแกรม ห้ามแก้ค่า */
    static int[] orderedIndex(int heading) {
        return ORDERED_INDEX[heading];
    }

    /** {@link #orderedWithBack} ในรูป index — อาร์เรย์ใช้ร่วมกันทั้งโปรแกรม ห้ามแก้ค่า */
    static int[] orderedWithBackIndex(int heading) {
        return ORDERED_WITH_BACK_INDEX[heading];
    }

    /** ทิศถัดไปเรียงตามลำดับความสำคัญ (ไม่รวมทิศย้อนกลับ) */
    public static List<BlockFace> ordered(BlockFace heading) {
        List<BlockFace> dirs = new ArrayList<>(5);
        if (heading == BlockFace.UP || heading == BlockFace.DOWN) {
            // แนวดิ่ง: ไปต่อทางเดิมก่อน แล้วกระจายแนวนอนตามเข็ม N,E,S,W
            dirs.add(heading);
            for (BlockFace f : HORIZONTAL) {
                dirs.add(f);
            }
            return dirs;
        }
        BlockFace left = leftOf(heading);
        dirs.add(heading);                 // หน้า
        dirs.add(left);                    // ซ้าย
        dirs.add(left.getOppositeFace());  // ขวา
        dirs.add(BlockFace.UP);            // บน
        dirs.add(BlockFace.DOWN);          // ล่าง
        return dirs;
    }

    /** ทุกทิศเรียงตามลำดับความสำคัญ รวมทิศย้อนกลับไว้ท้ายสุด (ใช้ตอนหา output รอบกระจก) */
    public static List<BlockFace> orderedWithBack(BlockFace heading) {
        List<BlockFace> dirs = ordered(heading);
        BlockFace back = heading.getOppositeFace();
        if (!dirs.contains(back)) {
            dirs.add(back);
        }
        return dirs;
    }

    /** ทิศซ้ายเมื่อหันหน้าไป heading (อ้างอิงแกนตั้งของโลก) */
    public static BlockFace leftOf(BlockFace heading) {
        switch (heading) {
            case NORTH:
                return BlockFace.WEST;
            case WEST:
                return BlockFace.SOUTH;
            case SOUTH:
                return BlockFace.EAST;
            case EAST:
                return BlockFace.NORTH;
            default:
                return BlockFace.NORTH;
        }
    }
}
