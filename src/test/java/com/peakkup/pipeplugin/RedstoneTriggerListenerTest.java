package com.peakkup.pipeplugin;

import com.peakkup.pipeplugin.listener.RedstoneTriggerListener;
import com.tcoded.folialib.FoliaLib;
import com.tcoded.folialib.impl.PlatformScheduler;
import com.tcoded.folialib.wrapper.task.WrappedTask;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.logging.Logger;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * เทสต์การจับ redstone ที่จ่ายเข้า sticky piston — โดยเฉพาะเคส "ไฟผ่านบล็อกทึบ"
 * (ปุ่มติดบล็อกข้าง piston) ซึ่งเดิมท่อไม่ตอบสนองเลย
 */
class RedstoneTriggerListenerTest {

    private final GridWorld w = new GridWorld();
    private final Map<String, Material> types = new HashMap<>();

    private final FoliaLib foliaLib = mock(FoliaLib.class);
    private final PlatformScheduler scheduler = mock(PlatformScheduler.class);
    private final NetworkDiscovery discovery = mock(NetworkDiscovery.class);
    private final ItemTransferService transfer = mock(ItemTransferService.class);
    private final PipeConfig config = mock(PipeConfig.class);

    RedstoneTriggerListenerTest() {
        when(foliaLib.getScheduler()).thenReturn(scheduler);
        when(scheduler.runAtLocation(any(Location.class), any())).thenReturn(new CompletableFuture<>());
        when(config.minPulseIntervalMillis()).thenReturn(0L);
    }

    private void set(int x, int y, int z, Material m) {
        types.put(x + "," + y + "," + z, m);
    }

    private void bake() {
        for (int x = -4; x <= 4; x++) {
            for (int y = -4; y <= 4; y++) {
                for (int z = -4; z <= 4; z++) {
                    when(w.block(x, y, z).getType())
                            .thenReturn(types.getOrDefault(x + "," + y + "," + z, Material.AIR));
                }
            }
        }
    }

    private RedstoneTriggerListener listener() {
        return new RedstoneTriggerListener(foliaLib, new NetworkRegistry(), discovery, transfer, config,
                mock(PipeLang.class), Logger.getLogger("test"));
    }

    /** sticky piston (0,0,0) หันเข้ากล่องทิศเหนือ มีกระจกท่อติดด้านตะวันออก */
    private Block pipeInput() {
        set(0, 0, -1, Material.CHEST);
        set(0, 0, 0, Material.STICKY_PISTON);
        w.setFacing(0, 0, 0, BlockFace.NORTH);
        set(1, 0, 0, Material.LIME_STAINED_GLASS);
        return w.block(0, 0, 0);
    }

    private void press(int x, int y, int z) {
        listener().onRedstone(new BlockRedstoneEvent(w.block(x, y, z), 0, 15));
    }

    @Test
    void buttonOnSolidBlockNextToPistonTriggersPipe() {
        Block piston = pipeInput();
        set(0, 0, 1, Material.STONE);          // บล็อกทึบข้าง piston
        set(0, 0, 2, Material.STONE_BUTTON);   // ปุ่มติดบล็อกนั้น (ห่าง piston 2 บล็อก)
        bake();
        when(piston.isBlockIndirectlyPowered()).thenReturn(true);

        PipeNetwork net = new PipeNetwork(w.loc(0, 0, 0), w.loc(0, 0, -1), Material.LIME_STAINED_GLASS,
                Set.of(w.loc(1, 0, 0)), List.of(), Map.of());
        when(discovery.discover(piston)).thenReturn(NetworkDiscovery.Result.of(net));

        RedstoneTriggerListener l = listener();
        l.onRedstone(new BlockRedstoneEvent(w.block(0, 0, 2), 0, 15));

        // ต้อง queue งานเช็คไฟของ piston และงานนั้นต้องสั่งย้ายของจริง
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Consumer<WrappedTask>> task = ArgumentCaptor.forClass(Consumer.class);
        verify(scheduler).runAtLocation(eq(w.loc(0, 0, 0)), task.capture());
        task.getValue().accept(mock(WrappedTask.class));
        verify(transfer).transfer(net);
    }

    @Test
    void buttonTouchingPistonStillTriggers() {
        pipeInput();
        set(0, 1, 0, Material.STONE_BUTTON);
        bake();

        press(0, 1, 0);

        verify(scheduler).runAtLocation(eq(w.loc(0, 0, 0)), any());
    }

    @Test
    void emptySourceSkipsDiscoveryAndTransfer() {
        // ท่อต่อ clock ไว้แต่กล่องต้นทางว่าง: ไม่ต้องค้นท่อ/สแกน frame/สั่งย้ายของเลย
        Block piston = pipeInput();
        set(0, 1, 0, Material.STONE_BUTTON);
        bake();
        when(piston.isBlockIndirectlyPowered()).thenReturn(true);
        when(discovery.sourceIsEmpty(piston)).thenReturn(true);

        listener().onRedstone(new BlockRedstoneEvent(w.block(0, 1, 0), 0, 15));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Consumer<WrappedTask>> task = ArgumentCaptor.forClass(Consumer.class);
        verify(scheduler).runAtLocation(eq(w.loc(0, 0, 0)), task.capture());
        task.getValue().accept(mock(WrappedTask.class));
        verify(discovery, never()).discover(any());
        verify(transfer, never()).transfer(any());
    }

    @Test
    void powerDoesNotPassThroughGlassOrAir() {
        // กระจก/อากาศไม่นำไฟใน vanilla -> ไม่ต้อง (และไม่ควร) ไปเช็ค piston ที่อยู่ถัดไป
        pipeInput();
        set(-1, 0, 0, Material.GLASS);
        set(-2, 0, 0, Material.STONE_BUTTON); // ปุ่ม - กระจก - piston
        set(0, 0, 2, Material.STONE_BUTTON);  // ปุ่ม - อากาศ - piston
        bake();

        press(-2, 0, 0);
        press(0, 0, 2);

        verify(scheduler, never()).runAtLocation(any(Location.class), any());
    }
}
