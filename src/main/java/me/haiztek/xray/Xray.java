package me.haiztek.xray;

import me.haiztek.xray.client.gui.XrayConfigScreen;
import me.haiztek.xray.config.XrayConfig;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

@Mod(Xray.MOD_ID)
public final class Xray
{
    public static final String MOD_ID = "xray";

    public Xray(FMLJavaModLoadingContext context)
    {
        context.registerConfig(ModConfig.Type.CLIENT, XrayConfig.SPEC, "xray-client.toml");
        context.registerExtensionPoint(
                ConfigScreenHandler.ConfigScreenFactory.class,
                () -> new ConfigScreenHandler.ConfigScreenFactory(XrayConfigScreen::new));
    }
}
