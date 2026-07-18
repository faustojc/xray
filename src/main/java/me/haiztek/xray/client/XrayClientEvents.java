package me.haiztek.xray.client;

import me.haiztek.xray.Xray;
import me.haiztek.xray.client.gui.XrayConfigScreen;
import me.haiztek.xray.config.XrayConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.TagsUpdatedEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.event.level.ChunkEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(modid = Xray.MOD_ID, value = Dist.CLIENT)
public final class XrayClientEvents
{
    private XrayClientEvents()
    {
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event)
    {
        if (event.phase == TickEvent.Phase.END)
        {
            Minecraft minecraft = Minecraft.getInstance();
            while (XrayClientModEvents.TOGGLE_XRAY.get().consumeClick())
            {
                boolean enabled = XrayConfig.toggleEnabled();
                if (minecraft.player != null)
                {
                    minecraft.player.displayClientMessage(
                            Component.translatable(enabled ? "message.xray.enabled" : "message.xray.disabled"),
                            true);
                }
            }
            while (XrayClientModEvents.OPEN_CONFIG.get().consumeClick())
            {
                if (minecraft.screen == null)
                {
                    minecraft.setScreen(new XrayConfigScreen(null));
                }
            }
            XrayScanner.INSTANCE.tick(minecraft);
        }
    }

    @SubscribeEvent
    public static void onLogin(ClientPlayerNetworkEvent.LoggingIn event)
    {
        XrayScanner.INSTANCE.reset();
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event)
    {
        XrayScanner.INSTANCE.reset();
    }

    @SubscribeEvent
    public static void onTagsUpdated(TagsUpdatedEvent event)
    {
        Minecraft.getInstance().execute(() -> {
            TargetCatalog.refresh();
            XrayScanner.INSTANCE.reset();
        });
    }

    @SubscribeEvent
    public static void onChunkLoad(ChunkEvent.Load event)
    {
        if (event.getLevel().isClientSide() && event.getChunk() instanceof LevelChunk chunk)
        {
            XrayScanner.INSTANCE.chunkLoaded(chunk);
        }
    }

    @SubscribeEvent
    public static void onChunkUnload(ChunkEvent.Unload event)
    {
        if (event.getLevel().isClientSide() && event.getChunk() instanceof LevelChunk chunk)
        {
            XrayScanner.INSTANCE.chunkUnloaded(chunk);
        }
    }

    @SubscribeEvent
    public static void onBlockBreak(BlockEvent.BreakEvent event)
    {
        if (event.getLevel().isClientSide())
        {
            XrayScanner.INSTANCE.invalidate(event.getPos());
        }
    }

    @SubscribeEvent
    public static void onBlockPlace(BlockEvent.EntityPlaceEvent event)
    {
        if (event.getLevel().isClientSide())
        {
            XrayScanner.INSTANCE.invalidate(event.getPos());
        }
    }

    @SubscribeEvent
    public static void onNeighborNotify(BlockEvent.NeighborNotifyEvent event)
    {
        if (event.getLevel().isClientSide())
        {
            XrayScanner.INSTANCE.invalidate(event.getPos());
        }
    }

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event)
    {
        XrayRenderer.render(event);
    }
}
