package nu.fgv.register.migration.basedata;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class BaseDataMappingTest {

    @Test
    void namesAreComparedWithoutCaseDiacriticsOrSpacing() {
        assertThat(BaseDataMapping.normalize("Gustaf E:son Vasa")).isEqualTo(BaseDataMapping.normalize("gustaf eson vasa"));
        assertThat(BaseDataMapping.normalize("Cæsarion")).isEqualTo(BaseDataMapping.normalize("Caesarion"));
        assertThat(BaseDataMapping.normalize("Kör & Orkester")).isEqualTo(BaseDataMapping.normalize("kor orkester"));
        assertThat(BaseDataMapping.normalize(null)).isEmpty();
    }
}
