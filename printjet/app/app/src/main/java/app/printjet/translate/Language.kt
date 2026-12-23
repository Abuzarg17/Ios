package app.printjet.translate

import java.text.Normalizer

/** A language to translate into: its BCP 47 [code], its [name] in English and its [own] name. */
data class Language(val code: String, val name: String, val own: String) {
    /** Written from right to left. */
    val rightToLeft: Boolean get() = code in setOf("ar", "he", "fa", "ur", "ps", "sd", "ug", "yi")
}

object Languages {

    /** The most used ones, in the order they are offered. */
    val popular = listOf(
        Language("en", "English", "English"),
        Language("de", "German", "Deutsch"),
        Language("fr", "French", "Français"),
        Language("hi", "Hindi", "हिन्दी"),
        Language("zh-Hans", "Chinese (Simplified)", "简体中文"),
        Language("zh-Hant", "Chinese (Traditional)", "繁體中文"),
        Language("pt", "Portuguese", "Português"),
        Language("ar", "Arabic", "العربية"),
        Language("id", "Indonesian", "Bahasa Indonesia"),
        Language("nl", "Dutch", "Nederlands"),
        Language("af", "Afrikaans", "Afrikaans"),
        Language("th", "Thai", "ไทย"),
        Language("ms", "Malay", "Bahasa Melayu"),
        Language("ko", "Korean", "한국어"),
        Language("sv", "Swedish", "Svenska"),
        Language("he", "Hebrew", "עברית"),
        Language("tr", "Turkish", "Türkçe"),
        Language("es", "Spanish", "Español"),
        Language("uk", "Ukrainian", "Українська"),
        Language("it", "Italian", "Italiano"),
        Language("ru", "Russian", "Русский"),
        Language("no", "Norwegian", "Norsk"),
        Language("ja", "Japanese", "日本語")
    )

    /** All others, by their English names. */
    val others = listOf(
        Language("sq", "Albanian", "Shqip"),
        Language("am", "Amharic", "አማርኛ"),
        Language("hy", "Armenian", "Հայերեն"),
        Language("az", "Azerbaijani", "Azərbaycanca"),
        Language("eu", "Basque", "Euskara"),
        Language("be", "Belarusian", "Беларуская"),
        Language("bn", "Bengali", "বাংলা"),
        Language("bs", "Bosnian", "Bosanski"),
        Language("bg", "Bulgarian", "Български"),
        Language("ca", "Catalan", "Català"),
        Language("ceb", "Cebuano", "Cebuano"),
        Language("ny", "Chichewa", "Chichewa"),
        Language("co", "Corsican", "Corsu"),
        Language("hr", "Croatian", "Hrvatski"),
        Language("cs", "Czech", "Čeština"),
        Language("da", "Danish", "Dansk"),
        Language("eo", "Esperanto", "Esperanto"),
        Language("et", "Estonian", "Eesti"),
        Language("fil", "Filipino", "Filipino"),
        Language("fi", "Finnish", "Suomi"),
        Language("fy", "Frisian", "Frysk"),
        Language("gl", "Galician", "Galego"),
        Language("ka", "Georgian", "ქართული"),
        Language("el", "Greek", "Ελληνικά"),
        Language("gu", "Gujarati", "ગુજરાતી"),
        Language("ht", "Haitian Creole", "Kreyòl ayisyen"),
        Language("ha", "Hausa", "Hausa"),
        Language("haw", "Hawaiian", "ʻŌlelo Hawaiʻi"),
        Language("hmn", "Hmong", "Hmoob"),
        Language("hu", "Hungarian", "Magyar"),
        Language("is", "Icelandic", "Íslenska"),
        Language("ig", "Igbo", "Igbo"),
        Language("ga", "Irish", "Gaeilge"),
        Language("jv", "Javanese", "Basa Jawa"),
        Language("kn", "Kannada", "ಕನ್ನಡ"),
        Language("kk", "Kazakh", "Қазақ тілі"),
        Language("km", "Khmer", "ខ្មែរ"),
        Language("rw", "Kinyarwanda", "Ikinyarwanda"),
        Language("ku", "Kurdish", "Kurdî"),
        Language("ky", "Kyrgyz", "Кыргызча"),
        Language("lo", "Lao", "ລາວ"),
        Language("la", "Latin", "Latina"),
        Language("lv", "Latvian", "Latviešu"),
        Language("lt", "Lithuanian", "Lietuvių"),
        Language("lb", "Luxembourgish", "Lëtzebuergesch"),
        Language("mk", "Macedonian", "Македонски"),
        Language("mg", "Malagasy", "Malagasy"),
        Language("ml", "Malayalam", "മലയാളം"),
        Language("mt", "Maltese", "Malti"),
        Language("mi", "Maori", "Te reo Māori"),
        Language("mr", "Marathi", "मराठी"),
        Language("mn", "Mongolian", "Монгол"),
        Language("my", "Myanmar (Burmese)", "မြန်မာ"),
        Language("ne", "Nepali", "नेपाली"),
        Language("or", "Odia", "ଓଡ଼ିଆ"),
        Language("ps", "Pashto", "پښتو"),
        Language("fa", "Persian", "فارسی"),
        Language("pl", "Polish", "Polski"),
        Language("pa", "Punjabi", "ਪੰਜਾਬੀ"),
        Language("ro", "Romanian", "Română"),
        Language("sm", "Samoan", "Gagana Sāmoa"),
        Language("gd", "Scots Gaelic", "Gàidhlig"),
        Language("sr", "Serbian", "Српски"),
        Language("st", "Sesotho", "Sesotho"),
        Language("sn", "Shona", "ChiShona"),
        Language("sd", "Sindhi", "سنڌي"),
        Language("si", "Sinhala", "සිංහල"),
        Language("sk", "Slovak", "Slovenčina"),
        Language("sl", "Slovenian", "Slovenščina"),
        Language("so", "Somali", "Soomaali"),
        Language("su", "Sundanese", "Basa Sunda"),
        Language("sw", "Swahili", "Kiswahili"),
        Language("tg", "Tajik", "Тоҷикӣ"),
        Language("ta", "Tamil", "தமிழ்"),
        Language("tt", "Tatar", "Татарча"),
        Language("te", "Telugu", "తెలుగు"),
        Language("tk", "Turkmen", "Türkmençe"),
        Language("ur", "Urdu", "اردو"),
        Language("ug", "Uyghur", "ئۇيغۇرچە"),
        Language("uz", "Uzbek", "Oʻzbekcha"),
        Language("vi", "Vietnamese", "Tiếng Việt"),
        Language("cy", "Welsh", "Cymraeg"),
        Language("xh", "Xhosa", "isiXhosa"),
        Language("yi", "Yiddish", "ייִדיש"),
        Language("yo", "Yoruba", "Yorùbá"),
        Language("zu", "Zulu", "isiZulu")
    )

    val all = popular + others

    fun of(code: String): Language? = all.firstOrNull { it.code == code }

    /** Those with [text] in one of their names, capitals and accents ignored. */
    fun find(text: String): List<Language> = plain(text).let { t -> all.filter { t in plain(it.name) || t in plain(it.own) } }

    private val marks = Regex("[\\u0300-\\u036f]")
    private fun plain(s: String) = Normalizer.normalize(s.trim().lowercase(), Normalizer.Form.NFD).replace(marks, "")
}
