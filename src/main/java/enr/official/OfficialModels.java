package enr.official;

import java.util.List;
import java.util.Map;

/**
 * Immutable records representing rows from the Spanish Ministry of Interior fixed-width .DAT files.
 */
public final class OfficialModels {

    private OfficialModels() {
    }

    public record PartyRecord(
            String code,
            String shortName,
            String fullName,
            String nationalCode
    ) {
    }

    public record MunicipalityRecord(
            String ccaaCode,
            String provinceCode,
            String municipalityCode,
            String name,
            long population,
            long census,
            long blankVotes,
            long nullVotes,
            long candidacyVotes
    ) {
        public String ineCode() {
            return provinceCode + municipalityCode;
        }

        public long validVotes() {
            return candidacyVotes + blankVotes;
        }
    }

    public record MunicipalityVoteRecord(
            String provinceCode,
            String municipalityCode,
            String partyCode,
            long votes
    ) {
        public String ineCode() {
            return provinceCode + municipalityCode;
        }
    }

    public record TerritorySummaryRecord(
            String ccaaCode,
            String provinceCode,
            String name,
            long population,
            long census,
            long blankVotes,
            long nullVotes,
            long candidacyVotes,
            int totalSeats
    ) {
        public boolean isNational() {
            return "99".equals(ccaaCode) && "99".equals(provinceCode);
        }

        public boolean isAutonomousCommunity() {
            return !"99".equals(ccaaCode) && "99".equals(provinceCode);
        }

        public boolean isProvince() {
            return !"99".equals(provinceCode);
        }

        public long validVotes() {
            return candidacyVotes + blankVotes;
        }
    }

    public record SuperiorVoteRecord(
            String ccaaCode,
            String provinceCode,
            String partyCode,
            long votes,
            int seats
    ) {
        public boolean isProvince() {
            return !"99".equals(provinceCode);
        }
    }

    public record OfficialDataset(
            Map<String, PartyRecord> partiesByCode,
            List<MunicipalityRecord> municipalities,
            List<MunicipalityVoteRecord> municipalityVotes,
            List<TerritorySummaryRecord> territories,
            List<SuperiorVoteRecord> superiorVotes
    ) {
    }
}