package io.github.renhaowan.platform.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class PageQueryTest {

    @Test
    void defaultsAndOffsetsAreComputedFromPageAndSize() {
        PageQuery defaults = PageQuery.of(null, null);
        assertThat(defaults.page()).isEqualTo(1);
        assertThat(defaults.size()).isEqualTo(10);
        assertThat(defaults.offset()).isZero();
        assertThat(defaults.limitClause()).isEqualTo("LIMIT 10 OFFSET 0");

        PageQuery third = PageQuery.of(3, 20);
        assertThat(third.offset()).isEqualTo(40);
        assertThat(third.limitClause()).isEqualTo("LIMIT 20 OFFSET 40");
    }

    @Test
    void rejectsInvalidPageOrSize() {
        assertThatThrownBy(() -> PageQuery.of(0, 10))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("page");
        assertThatThrownBy(() -> PageQuery.of(1, 0))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("size");
        assertThatThrownBy(() -> PageQuery.of(1, 101))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("size");
    }

    @Test
    void pageResultCarriesTotalAndMapsItems() {
        PageQuery query = PageQuery.of(2, 2);
        PageResult<Integer> result = PageResult.of(List.of(3, 4), 5, query);

        assertThat(result.total()).isEqualTo(5);
        assertThat(result.page()).isEqualTo(2);
        assertThat(result.size()).isEqualTo(2);
        assertThat(result.map(n -> "n" + n).items()).containsExactly("n3", "n4");
        assertThat(PageResult.of(null, 0, query).items()).isEmpty();
    }
}
