package vn.valoria.land.api.provider;

import vn.valoria.land.api.ValoriaLandAPI;

public final class ValoriaLandProvider {
    private static ValoriaLandAPI instance;

    private ValoriaLandProvider() {}

    public static void register(ValoriaLandAPI api) {
        instance = api;
    }

    public static void unregister(ValoriaLandAPI api) {
        if (instance == api) instance = null;
    }

    public static ValoriaLandAPI get() {
        if (instance == null) throw new IllegalStateException("ValoriaLand API is not registered");
        return instance;
    }

    public static boolean isRegistered() {
        return instance != null;
    }
}
