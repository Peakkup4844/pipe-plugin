package com.peakkup.pipeplugin;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.BlockFace;

import java.util.Objects;

/**
 * จุดปล่อยของหนึ่งจุด: piston (output) ที่ติดกับกระจกก้อนหนึ่งของท่อ และหันเข้า container
 *
 * เป็น value object (equals/hashCode ตาม 3 ตำแหน่ง + ชนิดกล่องปลายทาง) เพื่อให้เทียบ
 * "โทโพโลยีเดิมไหม" ได้ตอน re-discover ทุก pulse และให้ {@code List#contains} ใน PipeRouter
 * ถูกต้องเชิงความหมาย — รวมชนิดกล่องไว้ด้วยเพราะการเปลี่ยนกล่องปลายทาง (เช่น chest เป็น shulker)
 * เปลี่ยนกฎว่าอะไรใส่ลงไปได้ ต้องนับว่าเป็นคนละโทโพโลยี
 */
public final class PipeOutput {

    private final Location glassBlock;   // กระจกในท่อที่ output piston เกาะอยู่
    private final Location piston;       // ตัว output piston
    private final Location destContainer; // กล่องปลายทางที่ piston หันเข้า
    /** ชนิดบล็อกของกล่องปลายทาง ณ ตอนค้นท่อ — ใช้คัดชนิดของได้ตั้งแต่ฝั่งต้นทาง (ดู ContainerAccess#canHold) */
    private final Material destMaterial;

    public PipeOutput(Location glassBlock, Location piston, Location destContainer, Material destMaterial) {
        this.glassBlock = glassBlock;
        this.piston = piston;
        this.destContainer = destContainer;
        this.destMaterial = destMaterial;
    }

    public Location glassBlock() {
        return glassBlock;
    }

    public Location piston() {
        return piston;
    }

    public Location destContainer() {
        return destContainer;
    }

    public Material destMaterial() {
        return destMaterial;
    }

    /**
     * ด้านของกล่องปลายทางที่ output piston ประกบอยู่ = ด้านที่ของ "เข้า" กล่อง (ตรงข้ามกับทิศที่ piston หัน)
     * เช่น piston อยู่บนเตาหันลง → {@link BlockFace#UP} = ใส่จากด้านบน (ช่องวัตถุดิบ) แบบ hopper ที่วางบนเตา
     *
     * <p>คำนวณจากพิกัดสองจุดที่มีอยู่แล้ว ไม่เก็บเป็น field — คอนสตรักเตอร์และ equals/hashCode จึงเหมือนเดิม
     *
     * @return {@code null} ถ้า piston กับกล่องไม่ได้ติดกัน (ไม่เกิดกับ output ที่ค้นท่อเจอจริง)
     */
    public BlockFace entryFace() {
        if (piston == null || destContainer == null) {
            return null;
        }
        int dx = piston.getBlockX() - destContainer.getBlockX();
        int dy = piston.getBlockY() - destContainer.getBlockY();
        int dz = piston.getBlockZ() - destContainer.getBlockZ();
        if (Math.abs(dx) + Math.abs(dy) + Math.abs(dz) != 1) {
            return null; // ไม่ได้ประกบกันด้านใดด้านหนึ่งพอดี (ทแยง/ห่าง/ตำแหน่งเดียวกัน)
        }
        if (dy != 0) {
            return dy > 0 ? BlockFace.UP : BlockFace.DOWN;
        }
        if (dx != 0) {
            return dx > 0 ? BlockFace.EAST : BlockFace.WEST;
        }
        return dz > 0 ? BlockFace.SOUTH : BlockFace.NORTH;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof PipeOutput other)) {
            return false;
        }
        return destMaterial == other.destMaterial
                && Objects.equals(glassBlock, other.glassBlock)
                && Objects.equals(piston, other.piston)
                && Objects.equals(destContainer, other.destContainer);
    }

    @Override
    public int hashCode() {
        return Objects.hash(glassBlock, piston, destContainer, destMaterial);
    }
}
