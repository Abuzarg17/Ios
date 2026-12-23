package app.printjet.files

/**
 * A folder at the top of My files that PrintJet makes by itself for new documents of one kind,
 * when they come from nowhere in My files. See Library.folderFor.
 */
enum class AutoFolder(val title: String) {
    SCANS("Documents"),
    ID_CARDS("ID cards"),
    PASSPORTS("Passports"),
    RECEIPTS("Receipts"),
    MATH("Math"),
    COUNT("Count"),
    AREA("Measurements"),
    CONVERTED("Converted files")
}
