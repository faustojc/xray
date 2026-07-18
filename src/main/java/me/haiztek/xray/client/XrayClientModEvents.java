package me.haiztek.xray.client;

import com.mojang.blaze3d.platform.InputConstants;
import me.haiztek.xray.Xray;
import net.minecraft.client.KeyMapping;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ModelEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.common.util.Lazy;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import org.lwjgl.glfw.GLFW;

@Mod.EventBusSubscriber(modid = Xray.MOD_ID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class XrayClientModEvents
{
    static final Lazy<KeyMapping> TOGGLE_XRAY = Lazy.of(() -> new KeyMapping(
            "key.xray.toggle",
            KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_X,
            "key.categories.xray"));

    static final Lazy<KeyMapping> OPEN_CONFIG = Lazy.of(() -> new KeyMapping(
            "key.xray.open_config",
            KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_P,
            "key.categories.xray"));

    private XrayClientModEvents()
    {
    }

    @SubscribeEvent
    public static void onRegisterKeyMappings(RegisterKeyMappingsEvent event)
    {
        event.register(TOGGLE_XRAY.get());
        event.register(OPEN_CONFIG.get());
    }

    @SubscribeEvent
    public static void onClientSetup(FMLClientSetupEvent event)
    {
        event.enqueueWork(TargetCatalog::refresh);
    }

    @SubscribeEvent
    public static void onModelsBaked(ModelEvent.BakingCompleted event)
    {
        XrayRenderer.clearModelCache();
    }
}
