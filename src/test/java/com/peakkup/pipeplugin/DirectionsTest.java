package com.peakkup.pipeplugin;

import org.bukkit.block.BlockFace;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * เทสต์ตรรกะลำดับทิศ (pure ไม่พึ่ง server) — หัวใจของกฎ "ซ้ายก่อนขวา"
 */
class DirectionsTest {

    @Test
    void leftOfHorizontalIsCounterClockwise() {
        assertEquals(BlockFace.WEST, Directions.leftOf(BlockFace.NORTH));
        assertEquals(BlockFace.SOUTH, Directions.leftOf(BlockFace.WEST));
        assertEquals(BlockFace.EAST, Directions.leftOf(BlockFace.SOUTH));
        assertEquals(BlockFace.NORTH, Directions.leftOf(BlockFace.EAST));
    }

    @Test
    void leftOfVerticalFallsBackToNorth() {
        assertEquals(BlockFace.NORTH, Directions.leftOf(BlockFace.UP));
        assertEquals(BlockFace.NORTH, Directions.leftOf(BlockFace.DOWN));
    }

    @Test
    void orderedHorizontalIsFrontLeftRightUpDown() {
        assertEquals(
                List.of(BlockFace.NORTH, BlockFace.WEST, BlockFace.EAST, BlockFace.UP, BlockFace.DOWN),
                Directions.ordered(BlockFace.NORTH));
        assertEquals(
                List.of(BlockFace.EAST, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.UP, BlockFace.DOWN),
                Directions.ordered(BlockFace.EAST));
    }

    @Test
    void orderedHorizontalNeverContainsBack() {
        for (BlockFace h : List.of(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST)) {
            assertTrue(!Directions.ordered(h).contains(h.getOppositeFace()),
                    "ordered(" + h + ") ต้องไม่มีทิศย้อนกลับ");
        }
    }

    @Test
    void orderedVerticalContinuesThenSpreadsHorizontally() {
        assertEquals(
                List.of(BlockFace.UP, BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST),
                Directions.ordered(BlockFace.UP));
        assertEquals(
                List.of(BlockFace.DOWN, BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST),
                Directions.ordered(BlockFace.DOWN));
    }

    @Test
    void leftComesBeforeRightForEveryHorizontalHeading() {
        for (BlockFace h : List.of(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST)) {
            List<BlockFace> order = Directions.ordered(h);
            BlockFace left = Directions.leftOf(h);
            BlockFace right = left.getOppositeFace();
            assertTrue(order.indexOf(left) < order.indexOf(right),
                    "heading " + h + ": ซ้าย (" + left + ") ต้องมาก่อนขวา (" + right + ")");
        }
    }

    @Test
    void orderedWithBackAppendsBackLast() {
        List<BlockFace> withBack = Directions.orderedWithBack(BlockFace.NORTH);
        assertEquals(
                List.of(BlockFace.NORTH, BlockFace.WEST, BlockFace.EAST,
                        BlockFace.UP, BlockFace.DOWN, BlockFace.SOUTH),
                withBack);
    }

    @Test
    void orderedWithBackForVerticalAddsOpposite() {
        List<BlockFace> withBack = Directions.orderedWithBack(BlockFace.UP);
        assertEquals(BlockFace.DOWN, withBack.get(withBack.size() - 1));
        assertEquals(6, withBack.size());
    }

    @Test
    void indexTablesGiveTheSameOrderAsTheListMethodsForEveryHeading() {
        // PipeRouter เดินด้วยตาราง index — ถ้าลำดับเพี้ยนจากเมธอด public กฎ "ซ้ายก่อนขวา" จะเพี้ยนตาม
        assertEquals(6, new HashSet<>(Arrays.asList(Directions.FACES)).size());
        for (int f = 0; f < Directions.FACES.length; f++) {
            BlockFace h = Directions.FACES[f];
            assertEquals(f, Directions.index(h));
            assertEquals(h.getOppositeFace(), Directions.FACES[Directions.OPPOSITE[f]]);
            assertEquals(Directions.ordered(h), faces(Directions.orderedIndex(f)), "ordered(" + h + ")");
            assertEquals(Directions.orderedWithBack(h), faces(Directions.orderedWithBackIndex(f)),
                    "orderedWithBack(" + h + ")");
        }
        assertEquals(-1, Directions.index(BlockFace.NORTH_EAST));
        assertEquals(-1, Directions.index(BlockFace.SELF));
    }

    private static List<BlockFace> faces(int[] indices) {
        List<BlockFace> out = new ArrayList<>();
        for (int i : indices) {
            out.add(Directions.FACES[i]);
        }
        return out;
    }
}
