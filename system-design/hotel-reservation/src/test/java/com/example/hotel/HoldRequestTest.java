package com.example.hotel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class HoldRequestTest {
    static final LocalDate IN = LocalDate.parse("2027-03-12");
    static final LocalDate OUT = LocalDate.parse("2027-03-15");

    @Test
    void nightsRunFromCheckInUpToButNotIncludingCheckOut() {
        assertThat(new HoldRequest(7301, "STD-QUEEN", IN, OUT, 1).nights()).isEqualTo(3);
    }

    @Test
    void theFingerprintChangesWithAnyFieldAndOnlyThen() {
        HoldRequest r = new HoldRequest(7301, "STD-QUEEN", IN, OUT, 1);
        assertThat(r.fingerprint()).isEqualTo(new HoldRequest(7301, "STD-QUEEN", IN, OUT, 1).fingerprint());
        assertThat(r.fingerprint()).isNotEqualTo(new HoldRequest(7301, "STD-QUEEN", IN, OUT, 2).fingerprint());
        assertThat(r.fingerprint()).isNotEqualTo(new HoldRequest(7301, "KING-VIEW", IN, OUT, 1).fingerprint());
        assertThat(r.fingerprint()).isNotEqualTo(new HoldRequest(7301, "STD-QUEEN", IN, OUT.plusDays(1), 1).fingerprint());
    }

    @Test
    void impossibleStaysAreRejected() {
        assertThatThrownBy(() -> new HoldRequest(7301, "STD-QUEEN", OUT, IN, 1)).hasMessageContaining("after check_in");
        assertThatThrownBy(() -> new HoldRequest(7301, "STD-QUEEN", IN, IN, 1)).hasMessageContaining("after check_in");
        assertThatThrownBy(() -> new HoldRequest(7301, "STD-QUEEN", IN, OUT, 10)).hasMessageContaining("1 to 9");
        assertThatThrownBy(() -> new HoldRequest(7301, " ", IN, OUT, 1)).hasMessageContaining("room_type");
    }
}
