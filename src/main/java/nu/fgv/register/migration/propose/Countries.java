package nu.fgv.register.migration.propose;

import java.text.Normalizer;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Spexregister 1.x kept the country as free text ("Sverige", "USA"); Spexregister keeps an ISO 3166 code. Names are
 * matched in Swedish and English, ignoring case and diacritics, with the common short forms.
 */
final class Countries {

    private static final Map<String, String> BY_NAME = new HashMap<>();

    static {
        for (final String code : Locale.getISOCountries()) {
            final Locale country = new Locale.Builder().setRegion(code).build();

            BY_NAME.put(key(code), code);
            BY_NAME.put(key(country.getDisplayCountry(Locale.of("sv"))), code);
            BY_NAME.put(key(country.getDisplayCountry(Locale.ENGLISH)), code);
        }
        Map.of("usa", "US", "england", "GB", "storbritannien", "GB", "uk", "GB", "skottland", "GB", "holland", "NL",
                "sweden", "SE", "swe", "SE", "s", "SE", "tyskland", "DE").forEach(BY_NAME::put);
    }

    private Countries() {
    }

    /** The ISO code, or null when the text names no country. */
    static String code(final String text) {
        return text == null || text.isBlank() ? null : BY_NAME.get(key(text));
    }

    private static String key(final String text) {
        return Normalizer.normalize(text.strip().toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").replaceAll("[^\\p{Alnum}]", "");
    }
}
