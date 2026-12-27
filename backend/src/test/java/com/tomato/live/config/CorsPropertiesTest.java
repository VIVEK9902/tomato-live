package com.tomato.live.config;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CorsPropertiesTest {

    @Test
    void parsesExactHttpAndHttpsOriginsAndIgnoresBlankEntries() {
        CorsProperties props = new CorsProperties(" http://localhost:5173 , , https://demo.tomato.test ");
        assertThat(props.parsedAllowedOrigins())
                .isEqualTo(List.of("http://localhost:5173", "https://demo.tomato.test"));
    }

    @Test
    void returnsEmptyListWhenBlankOrNull() {
        assertThat(new CorsProperties(null).parsedAllowedOrigins()).isEmpty();
        assertThat(new CorsProperties("   ").parsedAllowedOrigins()).isEmpty();
    }

    @Test
    void rejectsWildcardOrigins() {
        assertThatThrownBy(() -> new CorsProperties("*").parsedAllowedOrigins())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CorsProperties("https://*.vercel.app").parsedAllowedOrigins())
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsPathsQueriesFragmentsUserInfoAndNonHttpSchemes() {
        assertThatThrownBy(() -> new CorsProperties("http://localhost:5173/").parsedAllowedOrigins())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CorsProperties("http://localhost:5173/api").parsedAllowedOrigins())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CorsProperties("http://localhost:5173?foo=bar").parsedAllowedOrigins())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CorsProperties("http://user@localhost:5173").parsedAllowedOrigins())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CorsProperties("ftp://localhost:5173").parsedAllowedOrigins())
                .isInstanceOf(IllegalArgumentException.class);
    }
}
