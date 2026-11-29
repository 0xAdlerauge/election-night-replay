package enr.official;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DhondtCalculatorTest {

    @Test
    void allocatesSeatsCorrectlyWithThreePercentBarrier() {
        // 100,000 valid votes (97,000 candidacy + 3,000 blank); 3% barrier = 3,000 votes
        Map<String, Long> votes = Map.of(
                "A", 50_000L,
                "B", 30_000L,
                "C", 14_100L,
                "D", 2_900L  // 2.9% -> excluded by 3% threshold
        );

        Map<String, Integer> seats = DhondtCalculator.allocate(votes, 100_000L, 7);

        assertEquals(Map.of("A", 4, "B", 2, "C", 1), seats);
        assertFalse(seats.containsKey("D"));
    }

    @Test
    void breaksExactQuotientTieByHigherTotalVotes() {
        // Quotients for 3rd seat: A has 40,000/2 = 20,000; B has 20,000/1 = 20,000 -> A wins tie
        Map<String, Long> votes = Map.of(
                "A", 40_000L,
                "B", 20_000L
        );

        Map<String, Integer> seats = DhondtCalculator.allocate(votes, 60_000L, 2);

        assertEquals(Map.of("A", 2), seats);
    }

    @Test
    void handlesZeroVotesOrZeroSeatsGracefully() {
        assertTrue(DhondtCalculator.allocate(Map.of("A", 1000L), 1000L, 0).isEmpty());
        assertTrue(DhondtCalculator.allocate(Map.of(), 1000L, 5).isEmpty());
    }
}