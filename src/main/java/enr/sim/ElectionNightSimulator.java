package enr.sim;

import enr.official.DhondtCalculator;
import enr.official.OfficialDatParser;
import enr.official.OfficialModels.*;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Reconstructs a progressive election night from municipality-level official data,
 * ordering municipalities from smallest to largest census to reproduce rural-first reporting bias.
 */
public class ElectionNightSimulator {

    private static final int[] TARGET_PERCENTAGES = {
            5, 10, 15, 20, 25, 30, 35, 40, 45, 50,
            55, 60, 65, 70, 75, 80, 85, 90, 95, 100
    };

    private static final Instant SIM_START_UTC = Instant.parse("2023-07-23T19:00:00Z"); // 21:00 CEST

    public record TerritorySnapshot(
            String code,
            String name,
            String level,
            String parentCode,
            int totalSeats,
            long totalCensus,
            BigDecimal countedPct,
            BigDecimal turnoutPct,
            long validVotes,
            long blankVotes,
            long nullVotes,
            Map<String, Long> votesByNationalParty,
            Map<String, Integer> seatsByNationalParty
    ) {
    }

    public record SimulatedSnapshot(
            int cutNumber,
            String electionCode,
            String sourceUrl,
            Instant capturedAt,
            String sha256,
            int rawBytes,
            List<TerritorySnapshot> territories
    ) {
        public TerritorySnapshot national() {
            return territories.stream()
                    .filter(t -> "ES".equals(t.code()))
                    .findFirst()
                    .orElseThrow();
        }
    }

    public List<SimulatedSnapshot> simulate(OfficialDataset ds, String electionCode) {
        Map<String, TerritorySummaryRecord> provinces = new LinkedHashMap<>();
        for (TerritorySummaryRecord t : ds.territories()) {
            if (t.isProvince()) {
                provinces.put(t.provinceCode(), t);
            }
        }

        Map<String, List<MunicipalityVoteRecord>> votesByMuni = new HashMap<>();
        for (MunicipalityVoteRecord v : ds.municipalityVotes()) {
            votesByMuni.computeIfAbsent(v.ineCode(), k -> new ArrayList<>()).add(v);
        }

        Map<String, Long> totalCensusByProv = new HashMap<>();
        long totalNationalCensus = 0L;
        for (MunicipalityRecord m : ds.municipalities()) {
            totalCensusByProv.merge(m.provinceCode(), m.census(), Long::sum);
            totalNationalCensus += m.census();
        }

        List<MunicipalityRecord> sorted = new ArrayList<>(ds.municipalities());
        sorted.sort(Comparator.comparingLong(MunicipalityRecord::census)
                .thenComparing(MunicipalityRecord::ineCode));

        Map<String, Long> countedCensusByProv = new HashMap<>();
        Map<String, Long> blankByProv = new HashMap<>();
        Map<String, Long> nullByProv = new HashMap<>();
        Map<String, Long> candByProv = new HashMap<>();
        Map<String, Map<String, Long>> votesByProvAndParty = new HashMap<>();

        List<SimulatedSnapshot> snapshots = new ArrayList<>();
        long cumulativeCensus = 0L;
        int nextTargetIdx = 0;
        int lastEmittedCount = 0;
        int cutNumber = 0;

        for (int i = 0; i < sorted.size(); i++) {
            MunicipalityRecord m = sorted.get(i);
            String prov = m.provinceCode();

            countedCensusByProv.merge(prov, m.census(), Long::sum);
            blankByProv.merge(prov, m.blankVotes(), Long::sum);
            nullByProv.merge(prov, m.nullVotes(), Long::sum);
            candByProv.merge(prov, m.candidacyVotes(), Long::sum);
            cumulativeCensus += m.census();

            Map<String, Long> provVotes = votesByProvAndParty.computeIfAbsent(prov, k -> new HashMap<>());
            for (MunicipalityVoteRecord v : votesByMuni.getOrDefault(m.ineCode(), List.of())) {
                provVotes.merge(v.partyCode(), v.votes(), Long::sum);
            }

            int includedCount = i + 1;
            boolean crossedTarget = false;
            while (nextTargetIdx < TARGET_PERCENTAGES.length) {
                long threshold = (totalNationalCensus * TARGET_PERCENTAGES[nextTargetIdx] + 99L) / 100L;
                if (cumulativeCensus >= threshold) {
                    crossedTarget = true;
                    nextTargetIdx++;
                } else {
                    break;
                }
            }

            boolean isLast = (includedCount == sorted.size());
            if ((crossedTarget || isLast) && includedCount > lastEmittedCount) {
                cutNumber++;
                snapshots.add(buildSnapshot(
                        cutNumber,
                        electionCode,
                        includedCount,
                        totalNationalCensus,
                        provinces,
                        totalCensusByProv,
                        countedCensusByProv,
                        blankByProv,
                        nullByProv,
                        candByProv,
                        votesByProvAndParty,
                        ds.partiesByCode()
                ));
                lastEmittedCount = includedCount;
            }
        }

        return snapshots;
    }

    private SimulatedSnapshot buildSnapshot(
            int cutNumber,
            String electionCode,
            int includedMunicipalities,
            long totalNationalCensus,
            Map<String, TerritorySummaryRecord> provinces,
            Map<String, Long> totalCensusByProv,
            Map<String, Long> countedCensusByProv,
            Map<String, Long> blankByProv,
            Map<String, Long> nullByProv,
            Map<String, Long> candByProv,
            Map<String, Map<String, Long>> votesByProvAndParty,
            Map<String, PartyRecord> partiesByCode
    ) {
        List<TerritorySnapshot> territorySnapshots = new ArrayList<>(provinces.size() + 1);

        long natCountedCensus = 0L;
        long natBlank = 0L;
        long natNull = 0L;
        long natValid = 0L;
        int natTotalSeats = 0;
        Map<String, Long> natVotes = new TreeMap<>();
        Map<String, Integer> natSeats = new TreeMap<>();

        for (TerritorySummaryRecord prov : provinces.values()) {
            String provCode = prov.provinceCode();
            long provTotalCensus = totalCensusByProv.getOrDefault(provCode, 0L);
            long provCounted = countedCensusByProv.getOrDefault(provCode, 0L);
            long provBlank = blankByProv.getOrDefault(provCode, 0L);
            long provNull = nullByProv.getOrDefault(provCode, 0L);
            long provCand = candByProv.getOrDefault(provCode, 0L);
            long provValid = provCand + provBlank;

            Map<String, Long> rawProvVotes = votesByProvAndParty.getOrDefault(provCode, Map.of());
            Map<String, Integer> rawProvSeats = DhondtCalculator.allocate(rawProvVotes, provValid, prov.totalSeats());

            Map<String, Long> provNatVotes = new TreeMap<>();
            Map<String, Integer> provNatSeats = new TreeMap<>();
            for (Map.Entry<String, Long> e : rawProvVotes.entrySet()) {
                String natCode = resolveNationalCode(e.getKey(), partiesByCode);
                provNatVotes.merge(natCode, e.getValue(), Long::sum);
                natVotes.merge(natCode, e.getValue(), Long::sum);
            }
            for (Map.Entry<String, Integer> e : rawProvSeats.entrySet()) {
                String natCode = resolveNationalCode(e.getKey(), partiesByCode);
                provNatSeats.merge(natCode, e.getValue(), Integer::sum);
                natSeats.merge(natCode, e.getValue(), Integer::sum);
            }

            natCountedCensus += provCounted;
            natBlank += provBlank;
            natNull += provNull;
            natValid += provValid;
            natTotalSeats += prov.totalSeats();

            territorySnapshots.add(new TerritorySnapshot(
                    "PROV-" + provCode,
                    prov.name(),
                    "PROVINCE",
                    "ES",
                    prov.totalSeats(),
                    provTotalCensus,
                    pct(provCounted, provTotalCensus),
                    pct(provValid + provNull, provCounted),
                    provValid,
                    provBlank,
                    provNull,
                    provNatVotes,
                    provNatSeats
            ));
        }

        TerritorySnapshot national = new TerritorySnapshot(
                "ES",
                "España",
                "NATIONAL",
                null,
                natTotalSeats,
                totalNationalCensus,
                pct(natCountedCensus, totalNationalCensus),
                pct(natValid + natNull, natCountedCensus),
                natValid,
                natBlank,
                natNull,
                natVotes,
                natSeats
        );
        territorySnapshots.add(0, national);

        String canonical = electionCode + "|cut=" + cutNumber
                + "|munis=" + includedMunicipalities
                + "|valid=" + natValid
                + "|votes=" + natVotes
                + "|seats=" + natSeats;
        byte[] payloadBytes = canonical.getBytes(StandardCharsets.UTF_8);

        return new SimulatedSnapshot(
                cutNumber,
                electionCode,
                "sim://official-2023/cut-" + String.format("%02d", cutNumber),
                SIM_START_UTC.plus(Duration.ofMinutes((cutNumber - 1L) * 8L)),
                sha256Hex(payloadBytes),
                payloadBytes.length,
                territorySnapshots
        );
    }

    private static String resolveNationalCode(String partyCode, Map<String, PartyRecord> partiesByCode) {
        PartyRecord record = partiesByCode.get(partyCode);
        return record != null ? record.nationalCode() : partyCode;
    }

    private static BigDecimal pct(long part, long total) {
        if (total <= 0 || part <= 0) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        BigDecimal value = BigDecimal.valueOf(part)
                .multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(total), 2, RoundingMode.HALF_UP);
        return value.compareTo(BigDecimal.valueOf(100)) > 0
                ? BigDecimal.valueOf(100).setScale(2, RoundingMode.HALF_UP)
                : value;
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    public static void main(String[] args) throws IOException {
        OfficialDataset ds = new OfficialDatParser("022307.DAT")
                .parseDirectory(Path.of("data/official-2023/municipios"));

        List<SimulatedSnapshot> cuts = new ElectionNightSimulator()
                .simulate(ds, "2023-07-CONGRESS-SIM");

        // Resolve national codes for the 4 main national parties by shortName
        Map<String, String> codeByShortName = new HashMap<>();
        for (PartyRecord p : ds.partiesByCode().values()) {
            if (p.code().equals(p.nationalCode())) {
                codeByShortName.putIfAbsent(p.shortName(), p.code());
            }
        }
        String pp = codeByShortName.getOrDefault("PP", "");
        String psoe = codeByShortName.getOrDefault("PSOE", "");
        String vox = codeByShortName.getOrDefault("VOX", "");
        String sumar = codeByShortName.getOrDefault("SUMAR", "");

        System.out.printf("Generated %d progressive election-night snapshots:%n%n", cuts.size());
        System.out.printf("%-4s | %-7s | %-7s | %5s | %5s | %5s | %5s | %5s%n",
                "Cut", "Counted", "Turnout", "PP", "PSOE", "VOX", "SUMAR", "Total");
        System.out.println("-----+---------+---------+-------+-------+-------+-------+------");

        for (SimulatedSnapshot s : cuts) {
            TerritorySnapshot es = s.national();
            int totalAllocated = es.seatsByNationalParty().values().stream().mapToInt(Integer::intValue).sum();
            System.out.printf("#%-3d | %6s%% | %6s%% | %5d | %5d | %5d | %5d | %5d%n",
                    s.cutNumber(),
                    es.countedPct(),
                    es.turnoutPct(),
                    es.seatsByNationalParty().getOrDefault(pp, 0),
                    es.seatsByNationalParty().getOrDefault(psoe, 0),
                    es.seatsByNationalParty().getOrDefault(vox, 0),
                    es.seatsByNationalParty().getOrDefault(sumar, 0),
                    totalAllocated);
        }
    }
}