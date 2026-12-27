package com.magd.tanweer.util

import com.magd.tanweer.R

/**
 * Explicit Arabic & English normalized subject alias mapping.
 * Never guesses subject identity via broad substring `.contains()` matching.
 */
object SubjectNormalizer {

    private val exactAliases: Map<String, String> = mapOf(
        // Biology
        "biology" to "biology",
        "bio" to "biology",
        "neighborhoods" to "biology",
        "al_ahya" to "biology",
        "الأحياء" to "biology",
        "الاحياء" to "biology",
        "أحياء" to "biology",
        "احياء" to "biology",
        "علم الأحياء" to "biology",
        "biology_act" to "biology_act",
        "biology_activities" to "biology_act",
        "neighborhoodsactivities" to "biology_act",
        "neighborhoods_activities" to "biology_act",
        "الأنشطة والتجارب - الأحياء" to "biology_act",
        "أنشطة الأحياء" to "biology_act",
        "انشطة الاحياء" to "biology_act",

        // Chemistry
        "chemistry" to "chemistry",
        "chem" to "chemistry",
        "الكيمياء" to "chemistry",
        "كيمياء" to "chemistry",
        "chemistry_act" to "chemistry_act",
        "chemistry_activities" to "chemistry_act",
        "chemistryactivities" to "chemistry_act",
        "الأنشطة والتجارب - الكيمياء" to "chemistry_act",
        "أنشطة الكيمياء" to "chemistry_act",
        "انشطة الكيمياء" to "chemistry_act",

        // Physics
        "physics" to "physics",
        "phys" to "physics",
        "physical_10th" to "physics",
        "physical_11th" to "physics",
        "physical_12th" to "physics",
        "الفيزياء" to "physics",
        "فيزياء" to "physics",
        "physics_act" to "physics_act",
        "physics_activities" to "physics_act",
        "physicsactivities" to "physics_act",
        "physical_actions_10th" to "physics_act",
        "physical_actions_11th" to "physics_act",
        "physical_actions_12th" to "physics_act",
        "الأنشطة والتجارب - الفيزياء" to "physics_act",
        "أنشطة الفيزياء" to "physics_act",
        "انشطة الفيزياء" to "physics_act",

        // Science
        "science" to "science",
        "sciences" to "science",
        "العلوم" to "science",
        "علوم" to "science",
        "science_act" to "science_act",
        "scienceactivities" to "science_act",
        "science_activities" to "science_act",
        "أنشطة العلوم" to "science_act",

        // Math
        "math" to "math",
        "maths" to "math",
        "mathematics" to "math",
        "الرياضيات" to "math",
        "رياضيات" to "math",
        "الجبر" to "math",
        "الهندسة" to "math",
        "calculus" to "math",
        "algebra" to "math",
        "geometry" to "math",
        "math_exercises" to "math_exercises",
        "تمارين الرياضيات" to "math_exercises",

        // English
        "english" to "english",
        "eng" to "english",
        "englishpupils" to "english",
        "english_pupils" to "english",
        "englishpubils" to "english",
        "english_pubils" to "english",
        "pupil_book" to "english",
        "اللغة الإنجليزية" to "english",
        "اللغة الانجليزية" to "english",
        "إنجليزي" to "english",
        "انجليزي" to "english",
        "english_work" to "english_work",
        "englishwork" to "english_work",
        "english_workbook" to "english_work",
        "english_activities" to "english_work",
        "workbook" to "english_work",
        "اللغة الإنجليزية (كتاب الأنشطة)" to "english_work",
        "أنشطة اللغة الإنجليزية" to "english_work",
        "english_handwriting" to "english_handwriting",
        "الخط الإنجليزي" to "english_handwriting",
        "english_handwriting_work" to "english_handwriting_work",
        "تدريبات الخط الإنجليزي" to "english_handwriting_work",

        // Arabic & sub-branches
        "arabic" to "arabic",
        "ar" to "arabic",
        "اللغة العربية" to "arabic",
        "عربي" to "arabic",
        "عربية" to "arabic",
        "syntax" to "syntax",
        "grammar" to "syntax",
        "nahw" to "syntax",
        "nahw_12th" to "syntax",
        "nahw_part1_10th" to "syntax",
        "nahw_part2_10th" to "syntax",
        "nahw_part1_11th" to "syntax",
        "nahw_part2_11th" to "syntax",
        "النحو" to "syntax",
        "النحو والصرف" to "syntax",
        "النحو والصرف والقواعد" to "syntax",
        "القواعد" to "syntax",
        "literature" to "literature",
        "adab" to "literature",
        "nosos_12th" to "literature",
        "nosos_part1_10th" to "literature",
        "nosos_part2_10th" to "literature",
        "nosos_part1_11th" to "literature",
        "nosos_part2_11th" to "literature",
        "texts" to "literature",
        "texts1" to "literature",
        "texts2" to "literature",
        "الأدب" to "literature",
        "الادب" to "literature",
        "الأدب والنصوص" to "literature",
        "الأدب والنصوص والبلاغة" to "literature",
        "البلاغة" to "literature",
        "reading" to "reading",
        "mutalaa" to "reading",
        "القراءة" to "reading",
        "القراءة والمطالعة" to "reading",
        "النصوص" to "reading",

        // Quran & Islamic
        "quran" to "quran",
        "quraan" to "quran",
        "القرآن" to "quran",
        "القران" to "quran",
        "القرآن الكريم" to "quran",
        "القرآن الكريم وتلاوته" to "quran",
        "التجويد" to "quran",
        "islamic" to "islamic",
        "islam" to "islamic",
        "islamic_education" to "islamic",
        "التربية الإسلامية" to "islamic",
        "التربية الاسلامية" to "islamic",
        "إسلامية" to "islamic",
        "اسلامية" to "islamic",
        "الفقه" to "islamic",
        "fiqh" to "islamic",
        "sirah" to "sirah",
        "sirprophet" to "sirah",
        "seerah" to "sirah",
        "al_sira_10th" to "sirah",
        "al_sira_12th" to "sirah",
        "al_sira_part1_11th" to "sirah",
        "al_sira_part2_11th" to "sirah",
        "السيرة" to "sirah",
        "السيرة النبوية" to "sirah",
        "السيرة النبوية الشريفة" to "sirah",
        "hadith" to "hadith",
        "الحديث" to "hadith",
        "الحديث الشريف" to "hadith",
        "الحديث الشريف وعلومه" to "hadith",
        "eman" to "eman",
        "iman" to "eman",
        "faith" to "eman",
        "al_eiman_10th" to "eman",
        "al_eiman_11th" to "eman",
        "al_eiman_12th" to "eman",
        "الإيمان" to "eman",
        "الايمان" to "eman",
        "الإيمان والتربية الإيمانية" to "eman",

        // Social studies, History, Geography, Civics
        "social" to "social",
        "social_studies" to "social",
        "socialstudies" to "social",
        "social_edu_7th" to "social",
        "الاجتماعيات" to "social",
        "الدراسات الاجتماعية" to "social",
        "history" to "history",
        "التاريخ" to "history",
        "تاريخ" to "history",
        "geography" to "geography",
        "geographic" to "geography",
        "geo" to "geography",
        "cartography" to "cartography",
        "principlescartography" to "cartography",
        "مبادئ علم الخرائط" to "cartography",
        "الجغرافيا" to "geography",
        "جغرافيا" to "geography",
        "civics" to "civics",
        "national_education" to "civics",
        "nationaleducation" to "civics",
        "التربية الوطنية" to "civics",
        "وطنية" to "civics",
        "yemen_society" to "yemen_society",
        "ymenisociety" to "yemen_society",
        "yemeni_society" to "yemen_society",
        "المجتمع اليمني" to "yemen_society",
        "المجتمع اليمني والقضايا المعاصرة" to "yemen_society",

        // Computer & IT
        "computer" to "computer",
        "computing" to "computer",
        "it" to "computer",
        "cs" to "computer",
        "informatics" to "computer",
        "الحاسوب" to "computer",
        "حاسوب" to "computer",
        "الحاسوب وتكنولوجيا المعلومات" to "computer",
        "تكنولوجيا المعلومات" to "computer",

        // Literary / Secondary electives
        "philosophy" to "philosophy",
        "phylasophy_12th" to "philosophy",
        "الفلسفة" to "philosophy",
        "فلسفة" to "philosophy",
        "logic" to "logic",
        "المنطق" to "logic",
        "منطق" to "logic",
        "psychology" to "psychology",
        "psychology_12th" to "psychology",
        "علم النفس" to "psychology",
        "sociology" to "sociology",
        "sociology_11th" to "sociology",
        "علم الاجتماع" to "sociology",
        "economics" to "economics",
        "economy" to "economics",
        "economic_11th" to "economics",
        "principleseconomy" to "economics",
        "الاقتصاد" to "economics",
        "اقتصاد" to "economics",

        // Early years / general
        "art" to "art",
        "arts" to "art",
        "الفنية" to "art",
        "التربية الفنية" to "art",
        "sports" to "sports",
        "pe" to "sports",
        "البدنية" to "sports",
        "التربية البدنية" to "sports",
        "kindergarten" to "kindergarten",
        "kg" to "kindergarten",
        "kg3_4" to "kindergarten",
        "kg4_5" to "kindergarten",
        "kg5_6" to "kindergarten",
        "الروضة" to "kindergarten",
        "رياض الأطفال" to "kindergarten",
        "طفولة مبكرة" to "kindergarten"
    )

    private val subSubjectsByParent: Map<String, Set<String>> = mapOf(
        "biology" to setOf("biology_act"),
        "chemistry" to setOf("chemistry_act"),
        "physics" to setOf("physics_act"),
        "science" to setOf("science_act"),
        "english" to setOf("english_work", "english_handwriting", "english_handwriting_work"),
        "math" to setOf("math_exercises"),
        "geography" to setOf("cartography")
    )

    fun normalizeKey(raw: String): String {
        val cleaned = raw.trim()
            .lowercase()
            .replace("-", "_")
            .replace(Regex("\\s+"), " ")
        exactAliases[cleaned]?.let { return it }
        val collapsed = cleaned.replace(" ", "_")
        exactAliases[collapsed]?.let { return it }
        return collapsed.ifEmpty { "general" }
    }

    fun subSubjectIds(parentSubjectId: String): Set<String> =
        subSubjectsByParent[normalizeKey(parentSubjectId)].orEmpty()

    fun legacyTokenAliasesForSubject(rawSubjectId: String): Set<String> {
        val norm = normalizeKey(rawSubjectId)
        val fromAliases = exactAliases.entries
            .filter { (key, target) ->
                target == norm && key.all { ch -> ch in 'a'..'z' || ch in '0'..'9' || ch == '_' }
            }
            .map { it.key }
        val extraKnown = when (norm) {
            "social" -> listOf("social_studies", "socialstudies", "social_edu_7th")
            "cartography" -> listOf("principlescartography")
            "math_exercises" -> listOf("math")
            "english_handwriting" -> listOf("englishpupils")
            "english_handwriting_work" -> listOf("englishwork")
            "biology_act" -> listOf("biology", "biologyactivities", "neighborhoodsactivities")
            "physics_act" -> listOf("physicsactivities", "physical_actions_10th", "physical_actions_11th", "physical_actions_12th")
            "chemistry_act" -> listOf("chemistryactivities")
            else -> emptyList()
        }
        return (fromAliases + extraKnown).toSet()
    }

    fun subjectMeta(rawSubjectId: String): Triple<String, String, String> {
        val norm = normalizeKey(rawSubjectId)
        return when (norm) {
            "biology_act" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_biology_act, "الأنشطة والتجارب - الأحياء"), "🧬")
            "biology" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_biology_full, "الأحياء (علم الأحياء)"), "🧬")
            "chemistry_act" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_chemistry_act, "الأنشطة والتجارب - الكيمياء"), "🧪")
            "chemistry" -> Triple(norm, AppLocaleManager.str(R.string.school_subject_chemistry, "الكيمياء"), "🧪")
            "physics_act" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_physics_act, "الأنشطة والتجارب - الفيزياء"), "⚡")
            "physics" -> Triple(norm, AppLocaleManager.str(R.string.school_subject_physics, "الفيزياء"), "⚡")
            "science_act" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_science_act, "أنشطة العلوم"), "🔬")
            "science" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_science, "العلوم"), "🔬")
            "english_work" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_english_work, "اللغة الإنجليزية (كتاب الأنشطة)"), "🇬🇧")
            "english_handwriting" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_english_handwriting, "الخط الإنجليزي"), "✍️")
            "english_handwriting_work" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_english_handwriting_work, "تدريبات الخط الإنجليزي"), "✍️")
            "english" -> Triple(norm, AppLocaleManager.str(R.string.school_subject_english, "اللغة الإنجليزية"), "🇬🇧")
            "syntax" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_syntax, "النحو والصرف والقواعد"), "📖")
            "literature" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_literature, "الأدب والنصوص والبلاغة"), "📖")
            "reading" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_reading, "القراءة والمطالعة"), "📖")
            "arabic" -> Triple(norm, AppLocaleManager.str(R.string.school_subject_arabic, "اللغة العربية"), "📖")
            "sirah" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_sirah, "السيرة النبوية الشريفة"), "🕌")
            "hadith" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_hadith, "الحديث الشريف وعلومه"), "🕌")
            "eman" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_eman, "الإيمان والتربية الإيمانية"), "✨")
            "quran" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_quran_recitation, "القرآن الكريم وتلاوته"), "✨")
            "islamic" -> Triple(norm, AppLocaleManager.str(R.string.school_subject_islamic, "التربية الإسلامية"), "🕌")
            "civics" -> Triple(norm, AppLocaleManager.str(R.string.school_subject_civics, "التربية الوطنية"), "🇾🇪")
            "yemen_society" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_yemen_society, "المجتمع اليمني والقضايا المعاصرة"), "🇾🇪")
            "social" -> Triple(norm, AppLocaleManager.str(R.string.school_subject_social, "الاجتماعيات"), "🌍")
            "cartography" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_cartography, "مبادئ علم الخرائط"), "🗺️")
            "geography" -> Triple(norm, AppLocaleManager.str(R.string.school_subject_geography, "الجغرافيا"), "🧭")
            "history" -> Triple(norm, AppLocaleManager.str(R.string.school_subject_history, "التاريخ"), "🏛️")
            "math_exercises" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_math_exercises, "تمارين الرياضيات"), "📝")
            "math" -> Triple(norm, AppLocaleManager.str(R.string.school_subject_math, "الرياضيات"), "📐")
            "computer" -> Triple(norm, AppLocaleManager.str(R.string.school_subject_computer, "الحاسوب وتكنولوجيا المعلومات"), "💻")
            "philosophy" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_philosophy, "الفلسفة"), "🧠")
            "logic" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_logic, "المنطق"), "🧩")
            "psychology" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_psychology, "علم النفس"), "💭")
            "sociology" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_sociology, "علم الاجتماع"), "👥")
            "economics" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_economics, "الاقتصاد"), "📊")
            "art" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_art, "التربية الفنية"), "🎨")
            "sports" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_sports, "التربية البدنية"), "⚽")
            "kindergarten" -> Triple(norm, AppLocaleManager.str(R.string.book_subject_kindergarten, "رياض الأطفال"), "🧸")
            else -> Triple(norm, norm.replace("_", " ").replaceFirstChar { it.uppercase() }, "📕")
        }
    }

    fun normalizeTrack(rawTrack: String?): String {
        val t = rawTrack?.trim()?.lowercase().orEmpty()
        return when (t) {
            "scientific", "science", "sci", "علمي", "العلمي", "المسار العلمي" -> "SCIENTIFIC"
            "literary", "literature", "lit", "أدبي", "ادبي", "الأدبي", "المسار الأدبي" -> "LITERARY"
            else -> "GENERAL"
        }
    }

    fun trackDisplayName(track: String): String = when (normalizeTrack(track)) {
        "SCIENTIFIC" -> AppLocaleManager.str(R.string.library_track_scientific, "المسار العلمي")
        "LITERARY" -> AppLocaleManager.str(R.string.library_track_literary, "المسار الأدبي")
        else -> AppLocaleManager.str(R.string.library_track_general, "عام")
    }
}
