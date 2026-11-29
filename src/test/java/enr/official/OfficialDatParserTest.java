package enr.official;

import enr.official.OfficialModels.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class OfficialDatParserTest {

    @Test
    void parsesFixedWidthFilesWithIso88591AndFiltersDistrict99(@TempDir Path dir) throws Exception {
        String suffix = "022307.DAT";

        // 03: Parties (with Ñ to verify ISO-8859-1 decoding)
        String psoeLine = "02202307" + "000002"
                + String.format("%-50s", "PSOE")
                + String.format("%-150s", "PARTIDO SOCIALISTA OBRERO ESPAÑOL")
                + "000002000002000002";
        Files.writeString(dir.resolve("03" + suffix), psoeLine + "\n", StandardCharsets.ISO_8859_1);

        // 05: Municipalities (one district 99 to keep, one district 01 to ignore)
        String muni99 = "022023071" + "01" + "04" + "001" + "99"
                + String.format("%-100s", "Abla")
                + "0013013000"
                + String.format("%08d", 1247)
                + "00002"
                + String.format("%08d%08d", 995, 995)
                + "00000000000000000000042600000564"
                + String.format("%08d%08d%08d", 4, 6, 737)
                + "0000000000000000000S";
        String muni01 = muni99.substring(0, 16) + "01" + muni99.substring(18);
        Files.writeString(dir.resolve("05" + suffix), muni99 + "\n" + muni01 + "\n", StandardCharsets.ISO_8859_1);

        // 06: Municipality votes (note: no CCAA code, starts with province 04)
        String vote99 = "022023071" + "04" + "001" + "99" + "000002" + "00000350" + "000";
        String vote01 = "022023071" + "04" + "001" + "01" + "000002" + "00000100" + "000";
        Files.writeString(dir.resolve("06" + suffix), vote99 + "\n" + vote01 + "\n", StandardCharsets.ISO_8859_1);

        // 07: Province summary (Almería, 6 seats)
        String provLine = "022023071" + "01" + "04" + "9"
                + String.format("%-50s", "Almería")
                + String.format("%08d", 740534)
                + "00837"
                + String.format("%08d%08d", 516108, 516114)
                + "00000000000000000019299600246896"
                + String.format("%08d%08d%08d", 2464, 3163, 318778)
                + String.format("%06d", 6)
                + "0000000000000000S";
        Files.writeString(dir.resolve("07" + suffix), provLine + "\n", StandardCharsets.ISO_8859_1);

        // 08: Province votes & seats
        String supVote = "022023071" + "01" + "04" + "9" + "000002" + "00093282" + "00002";
        Files.writeString(dir.resolve("08" + suffix), supVote + "\n", StandardCharsets.ISO_8859_1);

        OfficialDataset ds = new OfficialDatParser(suffix).parseDirectory(dir);

        assertEquals(1, ds.partiesByCode().size());
        assertEquals("PARTIDO SOCIALISTA OBRERO ESPAÑOL", ds.partiesByCode().get("000002").fullName());

        assertEquals(1, ds.municipalities().size());
        MunicipalityRecord abla = ds.municipalities().get(0);
        assertEquals("04001", abla.ineCode());
        assertEquals(995, abla.census());
        assertEquals(741, abla.validVotes());

        assertEquals(1, ds.municipalityVotes().size());
        assertEquals(350, ds.municipalityVotes().get(0).votes());

        assertEquals(1, ds.territories().size());
        assertEquals("Almería", ds.territories().get(0).name());
        assertEquals(6, ds.territories().get(0).totalSeats());

        assertEquals(1, ds.superiorVotes().size());
        assertEquals(2, ds.superiorVotes().get(0).seats());
    }
}