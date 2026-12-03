package ml.dev.mail.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Date;

import org.junit.jupiter.api.Test;

import jakarta.mail.search.ComparisonTerm;
import jakarta.mail.search.ReceivedDateTerm;
import ml.dev.common.exception.MLException;

class ReceivedDateTermTest {

    private static Date startOf(LocalDate day) {
        return Date.from(day.atStartOfDay(ZoneId.systemDefault()).toInstant());
    }

    @Test
    void withoutDaySearchesSinceToday() throws MLException {
        ReceivedDateTerm term = EmailService.receivedDateTerm(null);
        assertThat(term.getComparison()).isEqualTo(ComparisonTerm.GT);
        assertThat(term.getDate()).isEqualTo(startOf(LocalDate.now().minusDays(1)));
        assertThat(EmailService.receivedDateTerm(" ").getComparison()).isEqualTo(ComparisonTerm.GT);
    }

    @Test
    void withDaySearchesExactlyThatDay() throws MLException {
        ReceivedDateTerm term = EmailService.receivedDateTerm("2026-11-30");
        assertThat(term.getComparison()).isEqualTo(ComparisonTerm.EQ);
        assertThat(term.getDate()).isEqualTo(startOf(LocalDate.of(2026, 11, 30)));
    }

    @Test
    void invalidDayIsRejected() {
        assertThatThrownBy(() -> EmailService.receivedDateTerm("30.11.2026"))
                .isInstanceOf(MLException.class)
                .satisfies(e -> assertThat(((MLException) e).getHttpStatusCode()).isEqualTo(400));
    }

}
