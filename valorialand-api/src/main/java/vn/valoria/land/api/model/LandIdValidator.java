package vn.valoria.land.api.model;

import java.util.Locale;
import java.util.regex.Pattern;

public final class LandIdValidator {
    private static final Pattern VALID_ID = Pattern.compile("^[a-z0-9_-]{3,32}$");

    private LandIdValidator() {
    }

    public static String normalize(String input) {
        if (input == null) {
            throw new IllegalArgumentException("Land ID is required");
        }
        String normalized = input.trim().toLowerCase(Locale.ROOT);
        if (!VALID_ID.matcher(normalized).matches()) {
            throw new IllegalArgumentException("Land ID must match ^[a-z0-9_-]{3,32}$");
        }
        return normalized;
    }
}
