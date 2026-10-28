package com.peakkup.pipeplugin;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;

/**
 * เทสต์ {@link PipeOutput#entryFace()} — ด้านของกล่องปลายทางที่ของ "เข้า" ซึ่งกฎช่องของเตา/แท่นปรุงยาขึ้นกับมัน
 * (ผิดด้านเดียว = ถ่านลงช่องวัตถุดิบ หรือแร่ถูกปฏิเสธทั้งที่วาง piston ไว้บนเตาถูกแล้ว)
 */
class PipeOutputTest {

    private final World world = mock(World.class);
    private final Location dest = new Location(world, 10, 64, 10);

    private PipeOutput pistonAt(int x, int y, int z) {
        return new PipeOutput(new Location(world, x, y + 5, z), new Location(world, x, y, z), dest, Material.FURNACE);
    }

    @Test
    void entryFaceIsTheSideOfTheDestinationThePistonSitsOn() {
        assertEquals(BlockFace.UP, pistonAt(10, 65, 10).entryFace(), "piston บนเตา (หันลง) = ใส่จากด้านบน");
        assertEquals(BlockFace.DOWN, pistonAt(10, 63, 10).entryFace(), "piston ใต้เตา (หันขึ้น) = ใส่จากด้านล่าง");
        assertEquals(BlockFace.NORTH, pistonAt(10, 64, 9).entryFace());
        assertEquals(BlockFace.SOUTH, pistonAt(10, 64, 11).entryFace());
        assertEquals(BlockFace.EAST, pistonAt(11, 64, 10).entryFace());
        assertEquals(BlockFace.WEST, pistonAt(9, 64, 10).entryFace());
    }

    @Test
    void aPistonThatDoesNotTouchTheDestinationHasNoEntryFace() {
        assertNull(pistonAt(11, 65, 10).entryFace(), "แนวทแยงไม่ใช่ด้าน");
        assertNull(pistonAt(10, 66, 10).entryFace(), "ห่างสองบล็อก");
        assertNull(pistonAt(10, 64, 10).entryFace(), "ตำแหน่งเดียวกัน");
        assertNull(new PipeOutput(null, null, dest, Material.CHEST).entryFace());
    }

    @Test
    void theHelperDoesNotChangeValueEquality() {
        // ห้ามเพิ่ม field: PipeOutput ถูกเทียบโทโพโลยีทุก pulse ด้วย equals/hashCode
        PipeOutput a = pistonAt(10, 65, 10);
        PipeOutput b = pistonAt(10, 65, 10);
        a.entryFace();
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
    }
}
