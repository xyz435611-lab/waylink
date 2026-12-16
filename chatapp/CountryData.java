package chatapp;

import java.util.List;

public class CountryData {

    public record CountryOption(String flag, String iso, String name, String dialCode) {
        @Override
        public String toString() {
            return flag + "  " + name + " (" + dialCode + ")";
        }
    }

    public static final List<CountryOption> COUNTRIES = List.of(
        new CountryOption("\uD83C\uDDFA\uD83C\uDDF8", "US", "United States", "+1"),
        new CountryOption("\uD83C\uDDE7\uD83C\uDDE9", "BD", "Bangladesh", "+880"),
        new CountryOption("\uD83C\uDDEC\uD83C\uDDE7", "GB", "United Kingdom", "+44"),
        new CountryOption("\uD83C\uDDE8\uD83C\uDDE6", "CA", "Canada", "+1"),
        new CountryOption("\uD83C\uDDEE\uD83C\uDDF3", "IN", "India", "+91"),
        new CountryOption("\uD83C\uDDE6\uD83C\uDDFA", "AU", "Australia", "+61"),
        new CountryOption("\uD83C\uDDE9\uD83C\uDDEA", "DE", "Germany", "+49"),
        new CountryOption("\uD83C\uDDEB\uD83C\uDDF7", "FR", "France", "+33"),
        new CountryOption("\uD83C\uDDEF\uD83C\uDDF5", "JP", "Japan", "+81"),
        new CountryOption("\uD83C\uDDF0\uD83C\uDDF7", "KR", "South Korea", "+82"),
        new CountryOption("\uD83C\uDDF8\uD83C\uDDEC", "SG", "Singapore", "+65"),
        new CountryOption("\uD83C\uDDE6\uD83C\uDDEA", "AE", "United Arab Emirates", "+971"),
        new CountryOption("\uD83C\uDDF8\uD83C\uDDE6", "SA", "Saudi Arabia", "+966"),
        new CountryOption("\uD83C\uDDE7\uD83C\uDDF7", "BR", "Brazil", "+55"),
        new CountryOption("\uD83C\uDDEE\uD83C\uDDF9", "IT", "Italy", "+39"),
        new CountryOption("\uD83C\uDDEA\uD83C\uDDF8", "ES", "Spain", "+34"),
        new CountryOption("\uD83C\uDDF3\uD83C\uDDF1", "NL", "Netherlands", "+31"),
        new CountryOption("\uD83C\uDDF8\uD83C\uDDEA", "SE", "Sweden", "+46"),
        new CountryOption("\uD83C\uDDE8\uD83C\uDDED", "CH", "Switzerland", "+41"),
        new CountryOption("\uD83C\uDDF2\uD83C\uDDFE", "MY", "Malaysia", "+60"),
        new CountryOption("\uD83C\uDDEE\uD83C\uDDE9", "ID", "Indonesia", "+62"),
        new CountryOption("\uD83C\uDDF5\uD83C\uDDF0", "PK", "Pakistan", "+92"),
        new CountryOption("\uD83C\uDDF9\uD83C\uDDF7", "TR", "Turkey", "+90")
    );

    public static List<String> countryNames() {
        return COUNTRIES.stream().map(CountryOption::name).toList();
    }

    public static final List<String> LANGUAGES = List.of(
        "English",
        "\u09AC\u09BE\u0982\u09B2\u09BE (Bengali)",
        "Espa\u00F1ol",
        "Fran\u00E7ais",
        "\u0627\u0644\u0639\u0631\u0628\u064A\u0629",
        "\u0939\u093F\u0928\u094D\u0926\u0940",
        "\u65E5\u672C\u8A9E"
    );
}
