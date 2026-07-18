package me.haiztek.xray.client;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * Reflection-only detection of an active shader pack (Iris/Oculus via the Iris API,
 * OptiFine via its Shaders class), so the renderer can pick a pipeline-friendly render
 * stage without compiling against either mod. Every probe is best-effort: if a class or
 * member is missing, detection simply reports "no shader pack".
 */
final class ShaderPackCompat {
    private static final MethodHandle IRIS_SHADER_PACK_IN_USE;
    private static final MethodHandle IRIS_RENDERING_SHADOW_PASS;
    private static final MethodHandle OPTIFINE_SHADER_PACK_LOADED;

    static {
        MethodHandle packInUse = null;
        MethodHandle shadowPass = null;
        try {
            Class<?> apiClass = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            Object api = apiClass.getMethod("getInstance").invoke(null);
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            packInUse = lookup.findVirtual(apiClass, "isShaderPackInUse", MethodType.methodType(boolean.class))
                              .bindTo(api);
            try {
                shadowPass = lookup.findVirtual(apiClass, "isRenderingShadowPass", MethodType.methodType(boolean.class))
                                   .bindTo(api);
            } catch (Throwable absent) {
                shadowPass = null;
            }
        } catch (Throwable absent) {
            packInUse = null;
        }
        IRIS_SHADER_PACK_IN_USE = packInUse;
        IRIS_RENDERING_SHADOW_PASS = shadowPass;

        MethodHandle optifine = null;
        try {
            Class<?> shadersClass = Class.forName("net.optifine.shaders.Shaders");
            optifine = MethodHandles.publicLookup().findStaticGetter(shadersClass, "shaderPackLoaded", boolean.class);
        } catch (Throwable absent) {
            optifine = null;
        }
        OPTIFINE_SHADER_PACK_LOADED = optifine;
    }

    private ShaderPackCompat() {
    }

    static boolean shaderPackInUse() {
        try {
            if (IRIS_SHADER_PACK_IN_USE != null && (boolean) IRIS_SHADER_PACK_IN_USE.invokeExact()) {
                return true;
            }
            return OPTIFINE_SHADER_PACK_LOADED != null && (boolean) OPTIFINE_SHADER_PACK_LOADED.invokeExact();
        } catch (Throwable failed) {
            return false;
        }
    }

    static boolean renderingShadowPass() {
        try {
            return IRIS_RENDERING_SHADOW_PASS != null && (boolean) IRIS_RENDERING_SHADOW_PASS.invokeExact();
        } catch (Throwable failed) {
            return false;
        }
    }
}
