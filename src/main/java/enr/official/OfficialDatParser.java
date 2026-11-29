package enr.official;

import enr.official.OfficialModels.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

/**
 * Parses official Spanish Ministry of Interior fixed-width .DAT files (ISO-8859-1).
 */
public class OfficialDatParser {

    private final String fileSuffix;

    public OfficialDatParser(String fileSuffix) {
        this.fileSuffix = fileSuffix;
    }

    public OfficialDataset parseDirectory(Path dir) throws IOException {
        Map<String, PartyRecord> parties = parseParties(dir.resolve("03" + fileSuffix));
        List<MunicipalityRecord> municipalities = parseMunicipalities(dir.resolve("05" + fileSuffix));
        List<MunicipalityVoteRecord> muniVotes = parseMunicipalityVotes(dir.resolve("06" + fileSuffix));
        List<TerritorySummaryRecord> territories = parseTerritories(dir.resolve("07" + fileSuffix));
        List<SuperiorVoteRecord> superiorVotes = parseSuperiorVotes(dir.resolve("08" + fileSuffix));
        return new OfficialDataset(parties, municipalities, muniVotes, territories, superiorVotes);
    }

    public Map<String, PartyRecord> parseParties(Path file) throws IOException {
        Map<String, PartyRecord> parties = new LinkedHashMap<>();
        try (Stream<String> lines = Files.lines(file, StandardCharsets.ISO_8859_1)) {
            lines.filter(line -> line.length() >= 232).forEach(line -> {
                String code = line.substring(8, 14);
                String shortName = line.substring(14, 64).trim();
                String fullName = line.substring(64, 214).trim();
                String nationalCode = line.substring(226, 232);
                if ("000000".equals(nationalCode)) {
                    nationalCode = code;
                }
                parties.put(code, new PartyRecord(code, shortName, fullName, nationalCode));
            });
        }
        return parties;
    }

    public List<MunicipalityRecord> parseMunicipalities(Path file) throws IOException {
        List<MunicipalityRecord> result = new ArrayList<>();
        try (Stream<String> lines = Files.lines(file, StandardCharsets.ISO_8859_1)) {
            lines.filter(line -> line.length() >= 213).forEach(line -> {
                String district = line.substring(16, 18);
                if (!"99".equals(district)) {
                    return;
                }
                result.add(new MunicipalityRecord(
                        line.substring(9, 11),
                        line.substring(11, 13),
                        line.substring(13, 16),
                        line.substring(18, 118).trim(),
                        parseLong(line, 128, 136),
                        parseLong(line, 149, 157),
                        parseLong(line, 189, 197),
                        parseLong(line, 197, 205),
                        parseLong(line, 205, 213)
                ));
            });
        }
        return result;
    }

    public List<MunicipalityVoteRecord> parseMunicipalityVotes(Path file) throws IOException {
        List<MunicipalityVoteRecord> result = new ArrayList<>();
        try (Stream<String> lines = Files.lines(file, StandardCharsets.ISO_8859_1)) {
            lines.filter(line -> line.length() >= 30).forEach(line -> {
                String district = line.substring(14, 16);
                if (!"99".equals(district)) {
                    return;
                }
                result.add(new MunicipalityVoteRecord(
                        line.substring(9, 11),
                        line.substring(11, 14),
                        line.substring(16, 22),
                        parseLong(line, 22, 30)
                ));
            });
        }
        return result;
    }

    public List<TerritorySummaryRecord> parseTerritories(Path file) throws IOException {
        List<TerritorySummaryRecord> result = new ArrayList<>();
        try (Stream<String> lines = Files.lines(file, StandardCharsets.ISO_8859_1)) {
            lines.filter(line -> line.length() >= 155).forEach(line -> {
                String electoralDistrict = line.substring(13, 14);
                if (!"9".equals(electoralDistrict)) {
                    return;
                }
                result.add(new TerritorySummaryRecord(
                        line.substring(9, 11),
                        line.substring(11, 13),
                        line.substring(14, 64).trim(),
                        parseLong(line, 64, 72),
                        parseLong(line, 85, 93),
                        parseLong(line, 125, 133),
                        parseLong(line, 133, 141),
                        parseLong(line, 141, 149),
                        (int) parseLong(line, 149, 155)
                ));
            });
        }
        return result;
    }

    public List<SuperiorVoteRecord> parseSuperiorVotes(Path file) throws IOException {
        List<SuperiorVoteRecord> result = new ArrayList<>();
        try (Stream<String> lines = Files.lines(file, StandardCharsets.ISO_8859_1)) {
            lines.filter(line -> line.length() >= 33).forEach(line -> {
                String electoralDistrict = line.substring(13, 14);
                if (!"9".equals(electoralDistrict)) {
                    return;
                }
                result.add(new SuperiorVoteRecord(
                        line.substring(9, 11),
                        line.substring(11, 13),
                        line.substring(14, 20),
                        parseLong(line, 20, 28),
                        (int) parseLong(line, 28, 33)
                ));
            });
        }
        return result;
    }

    private static long parseLong(String line, int start, int end) {
        return Long.parseLong(line.substring(start, end).trim());
    }

    public static void main(String[] args) throws IOException {
        Path dir = Path.of("data/official-2023/municipios");
        OfficialDatParser parser = new OfficialDatParser("022307.DAT");
        OfficialDataset ds = parser.parseDirectory(dir);

        long provinces = ds.territories().stream().filter(TerritorySummaryRecord::isProvince).count();
        int seatsFrom07 = ds.territories().stream()
                .filter(TerritorySummaryRecord::isProvince)
                .mapToInt(TerritorySummaryRecord::totalSeats)
                .sum();
        int seatsFrom08 = ds.superiorVotes().stream()
                .filter(SuperiorVoteRecord::isProvince)
                .mapToInt(SuperiorVoteRecord::seats)
                .sum();

        System.out.printf("Parties (03): %d%n", ds.partiesByCode().size());
        System.out.printf("Municipalities (05, dist 99): %d%n", ds.municipalities().size());
        System.out.printf("Municipality vote rows (06, dist 99): %d%n", ds.municipalityVotes().size());
        System.out.printf("Provinces (07): %d | Total seats (07): %d | Assigned seats (08): %d%n",
                provinces, seatsFrom07, seatsFrom08);

        Map<String, Integer> seatsByNationalParty = new HashMap<>();
        Map<String, Long> votesByNationalParty = new HashMap<>();
        for (SuperiorVoteRecord v : ds.superiorVotes()) {
            if (!v.isProvince()) {
                continue;
            }
            PartyRecord party = ds.partiesByCode().get(v.partyCode());
            String natCode = party != null ? party.nationalCode() : v.partyCode();
            seatsByNationalParty.merge(natCode, v.seats(), Integer::sum);
            votesByNationalParty.merge(natCode, v.votes(), Long::sum);
        }

        System.out.println("\nTop 8 parties (official 2023 Congress):");
        seatsByNationalParty.entrySet().stream()
                .filter(e -> e.getValue() > 0)
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(8)
                .forEach(e -> {
                    PartyRecord p = ds.partiesByCode().get(e.getKey());
                    String name = p != null ? p.shortName() : e.getKey();
                    long votes = votesByNationalParty.getOrDefault(e.getKey(), 0L);
                    System.out.printf("  %-12s | %3d seats | %,10d votes%n", name, e.getValue(), votes);
                });
    }
}