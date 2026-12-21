package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class MeControllerTest {

    @AfterEach
    void clear() {
        UserContext.clear();
    }

    @Test
    void returnsCurrentPrincipalIdentityAndPermissions() {
        UserContext.set(new UserPrincipal(7L, "zhang", Set.of("STAFF"), Set.of("booking:list")));

        MeController.MeView view = new MeController().me();

        assertThat(view.uid()).isEqualTo(7L);
        assertThat(view.username()).isEqualTo("zhang");
        assertThat(view.roles()).containsExactly("STAFF");
        assertThat(view.permissions()).containsExactly("booking:list");
    }
}
