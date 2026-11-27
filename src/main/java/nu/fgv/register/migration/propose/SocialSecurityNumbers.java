package nu.fgv.register.migration.propose;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Builds the personal identity number Spexregister accepts from what Spexregister 1.x kept: a birth date and the last
 * four digits. Spexregister checks the pattern and the control digit ({@code Spexare.SOCIAL_SECURITY_NUMBER_PATTERN}
 * and {@code @Luhn}); a number that fails is sent as the birth date only, with a note.
 */
final class SocialSecurityNumbers {

    // Spexregister's Spexare.SOCIAL_SECURITY_NUMBER_PATTERN
    private static final Pattern PATTERN = Pattern.compile(
            "(19|20|21)([0-9]{2})((0[1-9])|(10|11|12))((0[1-9])|([1-2][0-9])|(3[0-1]))(-(\\d{3})(\\d))?");
    private static final DateTimeFormatter BIRTH_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");

    private SocialSecurityNumbers() {
    }

    /**
     * @param value the number to send, or null without a birth date
     * @param note  why the last four digits were left out, or null
     */
    record Result(String value, String note) {
    }

    static Result of(final LocalDate birthDate, final String lastFour) {
        if (birthDate == null) {
            return new Result(null, lastFour == null || lastFour.isBlank() ? null : "last four digits without a birth date, left out");
        }

        final String date = birthDate.format(BIRTH_DATE);

        if (lastFour == null || lastFour.isBlank()) {
            return valid(date) ? new Result(date, null) : new Result(null, "birth date " + date + " is not accepted, left out");
        }

        final String full = date + "-" + lastFour.strip();

        if (valid(full)) {
            return new Result(full, null);
        }
        return new Result(valid(date) ? date : null, "the last four digits do not match the birth date (control digit), left out");
    }

    static boolean valid(final String value) {
        final Matcher matcher = PATTERN.matcher(value);

        if (!matcher.matches()) {
            return false;
        }
        if (matcher.group(10) == null) {
            return true;
        }

        // Luhn over YYMMDDNNN, control digit last (groups 2, 3, 6, 11 and 12)
        final String digits = matcher.group(2) + matcher.group(3) + matcher.group(6) + matcher.group(11);
        int sum = 0;

        for (int i = 0; i < digits.length(); i++) {
            int d = (digits.charAt(i) - '0') * (i % 2 == 0 ? 2 : 1);

            sum += d > 9 ? d - 9 : d;
        }
        return (10 - sum % 10) % 10 == matcher.group(12).charAt(0) - '0';
    }
}
