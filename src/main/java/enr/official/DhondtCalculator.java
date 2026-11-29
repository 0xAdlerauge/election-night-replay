package enr.official;

import enr.official.OfficialModels.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;

/**
 * Exact D'Hondt seat allocation following Spanish LOREG (Art. 163):
 * - 3% threshold over valid votes (candidacy votes + blank votes) per constituency.
 * - Cross-multiplied integer comparisons to avoid floating-point rounding drift.
 * - Tie-breaker: higher total votes wins.
 */
public final class DhondtCalculator {

    private DhondtCalculator() {
    }

    public static Map<String, Integer> allocate(Map<String, Long> votesByParty, long validVotes, int totalSeats) {
        if (totalSeats <= 0 || validVotes <= 0 || votesByParty.isEmpty()) {
            return Map.of();
        }

        // Filter parties meeting the 3% legal threshold (exact integer math: votes * 100 >= validVotes * 3)
        List<String> eligible = new ArrayList<>();
        for (Map.Entry<String, Long> entry : votesByParty.entrySet()) {
            long votes = entry.getValue();
            if (votes > 0 && votes * 100L >= validVotes * 3L) {
                eligible.add(entry.getKey());
            }
        }
        if (eligible.isEmpty()) {
            return Map.of();
        }

        Map<String, Integer> seats = new HashMap<>();
        for (String party : eligible) {
            seats.put(party, 0);
        }

        for (int i = 0; i < totalSeats; i++) {
            String winner = null;
            long winnerVotes = -1;
            int winnerSeats = 0;

            for (String party : eligible) {
                long partyVotes = votesByParty.get(party);
                int partySeats = seats.get(party);

                if (winner == null) {
                    winner = party;
                    winnerVotes = partyVotes;
                    winnerSeats = partySeats;
                    continue;
                }

                // Compare partyVotes / (partySeats + 1) vs winnerVotes / (winnerSeats + 1)
                long lhs = partyVotes * (winnerSeats + 1L);
                long rhs = winnerVotes * (partySeats + 1L);

                if (lhs > rhs || (lhs == rhs && partyVotes > winnerVotes)
                        || (lhs == rhs && partyVotes == winnerVotes && party.compareTo(winner) < 0)) {
                    winner = party;
                    winnerVotes = partyVotes;
                    winnerSeats = partySeats;
                }
            }

            seats.put(winner, winnerSeats + 1);
        }

        seats.values().removeIf(s -> s == 0);
        return seats;
    }

    /**
     * Cross-checks our D'Hondt engine against the official 2023 results across all 52 provinces.
     */
    public static void main(String[] args) throws IOException {
        OfficialDataset ds = new OfficialDatParser("022307.DAT")
                .parseDirectory(Path.of("data/official-2023/municipios"));

        Map<String, TerritorySummaryRecord> provinces = new LinkedHashMap<>();
        for (TerritorySummaryRecord t : ds.territories()) {
            if (t.isProvince()) {
                provinces.put(t.provinceCode(), t);
            }
        }

        Map<String, Map<String, Long>> votesByProv = new HashMap<>();
        Map<String, Map<String, Integer>> officialSeatsByProv = new HashMap<>();
        for (SuperiorVoteRecord v : ds.superiorVotes()) {
            if (!v.isProvince()) {
                continue;
            }
            votesByProv.computeIfAbsent(v.provinceCode(), k -> new HashMap<>()).put(v.partyCode(), v.votes());
            if (v.seats() > 0) {
                officialSeatsByProv.computeIfAbsent(v.provinceCode(), k -> new HashMap<>()).put(v.partyCode(), v.seats());
            }
        }

        int matchedProvinces = 0;
        int totalCalculatedSeats = 0;

        for (TerritorySummaryRecord prov : provinces.values()) {
            Map<String, Long> votes = votesByProv.getOrDefault(prov.provinceCode(), Map.of());
            Map<String, Integer> calculated = allocate(votes, prov.validVotes(), prov.totalSeats());
            Map<String, Integer> official = officialSeatsByProv.getOrDefault(prov.provinceCode(), Map.of());

            totalCalculatedSeats += calculated.values().stream().mapToInt(Integer::intValue).sum();

            if (calculated.equals(official)) {
                matchedProvinces++;
            } else {
                System.out.printf("MISMATCH in %s (%s): calculated=%s official=%s%n",
                        prov.name(), prov.provinceCode(), calculated, official);
            }
        }

        System.out.printf("D'Hondt verification: %d/%d provinces matched | %d/350 seats allocated%n",
                matchedProvinces, provinces.size(), totalCalculatedSeats);
    }
}