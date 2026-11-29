package enr.sim;

import enr.official.OfficialModels.*;
import enr.sim.ElectionNightSimulator.SimulatedSnapshot;
import enr.sim.ElectionNightSimulator.TerritorySnapshot;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class ElectionNightSimulatorTest {

    @Test
    void simulatesRuralToUrbanSwingWithMonotonicProgressAndUniqueHashes() {
        Map<String, PartyRecord> parties = Map.of(
                "000001", new PartyRecord("000001", "RURAL", "Partido Rural", "000001"),
                "000002", new PartyRecord("000002", "URBAN", "Partido Urbano", "000002")
        );

        // Two small rural villages (Party 1 dominates) and one large city (Party 2 dominates)
        List<MunicipalityRecord> munis = List.of(
                new MunicipalityRecord("01", "28", "001", "Pueblo A", 1000, 1000, 0, 0, 800),
                new MunicipalityRecord("01", "28", "002", "Pueblo B", 1500, 1500, 0, 0, 1200),
                new MunicipalityRecord("01", "28", "003", "Gran Ciudad", 7500, 7500, 0, 0, 6000)
        );

        List<MunicipalityVoteRecord> muniVotes = List.of(
                new MunicipalityVoteRecord("28", "001", "000001", 700),
                new MunicipalityVoteRecord("28", "001", "000002", 100),
                new MunicipalityVoteRecord("28", "002", "000001", 1000),
                new MunicipalityVoteRecord("28", "002", "000002", 200),
                new MunicipalityVoteRecord("28", "003", "000001", 1000),
                new MunicipalityVoteRecord("28", "003", "000002", 5000)
        );

        List<TerritorySummaryRecord> territories = List.of(
                new TerritorySummaryRecord("01", "28", "Madrid", 10000, 10000, 0, 0, 8000, 10)
        );

        OfficialDataset ds = new OfficialDataset(parties, munis, muniVotes, territories, List.of());
        List<SimulatedSnapshot> cuts = new ElectionNightSimulator().simulate(ds, "TEST-SIM");

        assertEquals(3, cuts.size());

        // Early cut (Pueblo A, 10%): Party 1 leads strongly
        TerritorySnapshot first = cuts.get(0).national();
        assertEquals(new BigDecimal("10.00"), first.countedPct());
        assertTrue(first.seatsByNationalParty().get("000001") > first.seatsByNationalParty().getOrDefault("000002", 0));

        // Final cut (100%): Gran Ciudad flips the winner to Party 2
        TerritorySnapshot last = cuts.get(cuts.size() - 1).national();
        assertEquals(new BigDecimal("100.00"), last.countedPct());
        assertTrue(last.seatsByNationalParty().get("000002") > last.seatsByNationalParty().get("000001"));

        // Progress strictly increases and SHA-256 hashes are unique 64-char hex strings
        Set<String> hashes = new HashSet<>();
        BigDecimal prev = BigDecimal.ZERO;
        for (SimulatedSnapshot cut : cuts) {
            BigDecimal current = cut.national().countedPct();
            assertTrue(current.compareTo(prev) > 0);
            prev = current;
            assertEquals(64, cut.sha256().length());
            assertTrue(hashes.add(cut.sha256()));
        }
    }
}