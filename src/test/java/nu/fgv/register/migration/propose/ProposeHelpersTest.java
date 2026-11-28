package nu.fgv.register.migration.propose;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class ProposeHelpersTest {

    @Test
    void aValidNumberIsSentWhole() {
        final SocialSecurityNumbers.Result result = SocialSecurityNumbers.of(LocalDate.of(1981, 12, 28), "9874");

        assertThat(result.value()).isEqualTo("19811228-9874");
        assertThat(result.note()).isNull();
    }

    @Test
    void aWrongControlDigitKeepsTheBirthDateOnly() {
        final SocialSecurityNumbers.Result result = SocialSecurityNumbers.of(LocalDate.of(1981, 12, 28), "9875");

        assertThat(result.value()).isEqualTo("19811228");
        assertThat(result.note()).contains("control digit");
    }

    @Test
    void aBirthDateAloneIsSent() {
        assertThat(SocialSecurityNumbers.of(LocalDate.of(1955, 3, 1), null).value()).isEqualTo("19550301");
        assertThat(SocialSecurityNumbers.of(null, null).value()).isNull();
    }

    @Test
    void countriesAreMatchedBySwedishAndEnglishNames() {
        assertThat(Countries.code("Sverige")).isEqualTo("SE");
        assertThat(Countries.code(" sweden ")).isEqualTo("SE");
        assertThat(Countries.code("Norge")).isEqualTo("NO");
        assertThat(Countries.code("USA")).isEqualTo("US");
        assertThat(Countries.code("Österrike")).isEqualTo("AT");
        assertThat(Countries.code("Atlantis")).isNull();
        assertThat(Countries.code("")).isNull();
    }
}
