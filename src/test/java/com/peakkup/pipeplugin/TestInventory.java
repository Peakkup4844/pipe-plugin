package com.peakkup.pipeplugin;

import org.bukkit.Material;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.HashMap;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/**
 * inventory จำลองที่หนุนด้วย array — ทำตัวเหมือน CraftInventory พอสำหรับทุกทางที่ท่อใช้:
 * getSize / getContents / getStorageContents / getItem / setItem / getType / getMaxStackSize / addItem
 *
 * <p>{@code addItem} ทำตามลำดับของ CraftInventory: เติมกองชนิดเดียวกันที่ยังไม่เต็มก่อน แล้วค่อยลงช่องว่าง
 * และ<b>ไม่รู้จักหน้าที่ของช่องเลย</b>เหมือนของจริง — เตาจำลองจึงแสดงบั๊กเดิมได้ (แร่ล้นลงช่องเชื้อเพลิง)
 * ต้องติดตั้ง {@link BukkitStub} ก่อน เพราะการเทียบชนิดใช้ {@code isSimilar}
 */
final class TestInventory {

    private TestInventory() {
    }

    static Inventory of(InventoryType type, ItemStack... slots) {
        Inventory inv = mock(Inventory.class);
        lenient().when(inv.getType()).thenReturn(type);
        lenient().when(inv.getSize()).thenReturn(slots.length);
        lenient().when(inv.getMaxStackSize()).thenReturn(64);
        lenient().when(inv.getContents()).thenAnswer(i -> slots.clone());
        lenient().when(inv.getStorageContents()).thenAnswer(i -> slots.clone());
        lenient().when(inv.getItem(anyInt())).thenAnswer(i -> slots[(int) i.getArgument(0)]);
        lenient().doAnswer(i -> {
            ItemStack put = i.getArgument(1);
            slots[(int) i.getArgument(0)] = put == null ? null : put.clone(); // ของจริงก๊อปลง NMS เสมอ
            return null;
        }).when(inv).setItem(anyInt(), any());
        lenient().doAnswer(i -> {
            Object[] raw = i.getRawArguments();
            if (raw.length == 1 && raw[0] instanceof ItemStack[] arr) {
                return addItem(slots, arr);
            }
            return new HashMap<Integer, ItemStack>();
        }).when(inv).addItem(any(ItemStack[].class));
        return inv;
    }

    /** กล่อง 27 ช่องที่มีของตามที่ให้ไว้ช่องแรก ๆ */
    static ItemStack[] chest(ItemStack... first) {
        ItemStack[] slots = new ItemStack[27];
        System.arraycopy(first, 0, slots, 0, first.length);
        return slots;
    }

    /** กล่อง 27 ช่องที่เต็มด้วยของชนิดนี้ทุกช่อง */
    static ItemStack[] fullChestOf(Material type) {
        ItemStack[] slots = new ItemStack[27];
        for (int i = 0; i < slots.length; i++) {
            slots[i] = new ItemStack(type, type.getMaxStackSize());
        }
        return slots;
    }

    /** จำนวนของในช่องนี้ (ช่องว่าง = 0) — ให้ assertion ที่ล้มบอกตัวเลข แทน NullPointerException */
    static int amount(Inventory inv, int slot) {
        ItemStack s = inv.getItem(slot);
        return s == null ? 0 : s.getAmount();
    }

    static int count(Inventory inv, Material type) {
        int n = 0;
        for (ItemStack s : inv.getContents()) {
            if (s != null && s.getType() == type) {
                n += s.getAmount();
            }
        }
        return n;
    }

    private static HashMap<Integer, ItemStack> addItem(ItemStack[] slots, ItemStack[] items) {
        HashMap<Integer, ItemStack> leftover = new HashMap<>();
        for (int n = 0; n < items.length; n++) {
            ItemStack item = items[n].clone();
            for (int i = 0; i < slots.length && item.getAmount() > 0; i++) {
                ItemStack s = slots[i];
                if (s != null && s.getAmount() < s.getMaxStackSize() && s.isSimilar(item)) {
                    int move = Math.min(item.getAmount(), s.getMaxStackSize() - s.getAmount());
                    s.setAmount(s.getAmount() + move);
                    item.setAmount(item.getAmount() - move);
                }
            }
            for (int i = 0; i < slots.length && item.getAmount() > 0; i++) {
                if (slots[i] == null) {
                    ItemStack put = item.clone();
                    put.setAmount(Math.min(item.getAmount(), 64));
                    slots[i] = put;
                    item.setAmount(item.getAmount() - put.getAmount());
                }
            }
            if (item.getAmount() > 0) {
                leftover.put(n, item);
            }
        }
        return leftover;
    }
}
