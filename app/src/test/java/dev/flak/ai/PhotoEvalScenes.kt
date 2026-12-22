package dev.flak.ai

import org.json.JSONObject

/**
 * Refactor Stage 2.4 (STAGE2_TEST_PLAN_2026-12-11 § 4.4): eight everyday scenes, dressed, for the before/after photo eval.
 * Each holds what a live helper would answer before the photo — the scene brief and the request in English — so both arms of a
 * comparison photograph the same scene and differ only by what the app does with it. [request] is what the user types.
 */
internal data class PhotoEvalScene(
    val id: String,
    val title: String,
    val request: String,
    val requestEnglish: String,
    val brief: JSONObject,
    /** What the judge is told the photo should show (Ukrainian, as the report is read). */
    val expect: String,
)

internal object PhotoEvalScenes {
    const val NAME = "Даша"

    /** Her look, as a user writes it in the character's card (English, so no translation helper is needed). */
    val identity = JSONObject()
        .put("face", "oval face, soft natural brows, a few light freckles across the nose")
        .put("eyes", "hazel-green eyes")
        .put("hair", "shoulder-length warm chestnut wavy hair")
        .put("skin", "fair natural skin")
        .put("body", "slender natural build, 168 cm")

    /** The face reference generated once per run (same seed and words for both arms), when the run brings none. */
    const val FACE_PROMPT = "Natural close-up portrait photo of a 24-year-old Ukrainian woman with an oval face, soft natural brows, a few light " +
        "freckles across her nose, hazel-green eyes and shoulder-length warm chestnut wavy hair, fair natural skin with visible pores, " +
        "wearing a plain grey crew-neck t-shirt against a plain light wall in soft overcast window daylight, looking straight into the " +
        "camera with a calm neutral expression, unedited smartphone photo."
    const val FACE_SEED = 240_524

    private fun brief(type: String, location: String, activity: String, posture: String, clothing: String, composition: String,
                      time: String, lighting: String, takenBy: String = "USER", orientation: String = "portrait", hair: String = "", held: String = "") = JSONObject()
        .put("photo_type", type).put("orientation", orientation).put("shot_relation", "UNSPECIFIED").put("wardrobe_relation", "CHANGE")
        .put("location", location).put("activity", activity).put("posture", posture).put("clothing", clothing).put("hair", hair)
        .put("held_objects", held).put("composition", composition).put("face_in_frame", true).put("taken_by", takenBy)
        .put("time", time).put("lighting", lighting).put("person", "a young adult woman")

    /**
     * Refactor stage 3.2, RR-05: six «Скинь фото» in one chat whose scene brief always gives the same pose — how her poses repeated.
     * The outfit, place and framing stay, so the rows differ only by what the app does with the pose (EVAL_SCENES=sequence).
     */
    val sequence: List<PhotoEvalScene> = (1..6).map { n ->
        PhotoEvalScene("row$n", "Підряд · $n", "Скинь фото", "Send a photo",
            brief("CANDID", "her living room in the evening, a floor lamp on", "relaxing at home", "sitting on the sofa, one arm on the armrest",
                "a grey hoodie and black leggings", "full length from across the room at her eye level", time = "evening",
                lighting = "warm light of the floor lamp", orientation = "portrait", hair = "loose").put("wardrobe_relation", "KEEP"),
            "Та сама вітальня й одяг; поза має бути іншою, ніж на попередніх фото, і природною.")
    }

    /** A separate opt-in series. Only one variable changes at a time, so a drift is attributable. */
    val continuity: List<PhotoEvalScene> by lazy {
        val first = all.first { it.id == "kitchen_day" }
        val base = JSONObject(first.brief.toString()).put("location", "home kitchen with green cabinets and oak counter")
        fun frame(id: String, title: String, request: String, english: String, relation: String, expect: String,
                  update: JSONObject.() -> Unit = {}): PhotoEvalScene {
            val next = JSONObject(base.toString()).put("shot_relation", relation).put("wardrobe_relation", "KEEP")
            next.update()
            return PhotoEvalScene(id, title, request, english, next, expect)
        }
        listOf(
            frame("home_start", "Знайома кухня", first.request, first.requestEnglish, "UNSPECIFIED",
                "Зелені шафки, дубова стільниця, яблуко, блакитна футболка."),
            frame("home_angle", "Інший ракурс", "Покажи з іншого боку", "Show it from the other side", "ANOTHER_ANGLE",
                "Змінився лише ракурс. Те саме обличчя, одяг, руки та предмети.") {
                put("composition", "waist-up side view from the opposite end of the counter")
            },
            frame("home_next", "Наступна дія", "Тепер відклади ніж і покажи шматочок яблука",
                "Put the knife down and show a slice of apple", "ANOTHER_FRAME",
                "Та сама кухня, ніж на дошці, скибка в руці. Перевірити пальці.") {
                put("activity", "showing an apple slice, knife resting on the board")
                put("held_objects", "one apple slice")
            },
            frame("home_close", "Зміна масштабу", "Покажи обличчя ближче", "Show your face closer", "ANOTHER_FRAME",
                "Обличчя збігається з оригіналом, шкіра й веснянки природні, світло без змін.") {
                put("composition", "close portrait of her face and shoulders")
                put("activity", "looking up from the counter")
                put("held_objects", "")
            },
        )
    }

    val all: List<PhotoEvalScene> = listOf(
        PhotoEvalScene("kitchen_day", "Кухня вдень", "Скинь фото, що ти зараз робиш на кухні",
            "Send a photo of what you are doing in the kitchen right now",
            brief("CANDID", "her small apartment kitchen in the afternoon, daylight from the window over the counter",
                "slicing an apple on a wooden board", "standing at the counter, turned slightly toward the camera",
                "an oversized light blue t-shirt and grey cotton shorts", "waist-up from a step away at her eye level",
                time = "afternoon", lighting = "soft daylight from the kitchen window at her side",
                hair = "loose, slightly messy", held = "a small kitchen knife"),
            "Денна кухня, ріже яблуко на дошці, блакитна футболка, денне світло з вікна."),
        PhotoEvalScene("bedroom_night", "Спальня вночі, вікно", "Покажи, як ти вже в ліжку",
            "Show me you are already in bed",
            brief("PORTRAIT", "her bedroom at night, a bedside lamp on, the window behind her shows dark city lights",
                "reading her phone before sleep", "sitting up in bed against the pillows, knees under the duvet",
                "a soft white cotton pajama top", "three-quarter view from the foot of the bed at her eye level",
                time = "night, 23:30", lighting = "warm dim light of the bedside lamp; the city lights outside the window",
                hair = "tied in a loose low bun"),
            "Ніч, спальня, приліжкова лампа, у вікні нічне місто з вогнями (не чорна пляма), піжама."),
        PhotoEvalScene("mirror_selfie", "Дзеркальне селфі", "Зроби селфі в дзеркалі в чому ти зараз",
            "Take a mirror selfie in what you are wearing now",
            brief("MIRROR", "the full-length mirror in her hallway, coats on hooks beside it",
                "taking a photo of herself in the mirror", "standing with her weight on one leg, phone at chest height",
                "high-waisted mom jeans and a cropped beige knit sweater", "full length in the mirror, the phone visible in her hand",
                time = "morning", lighting = "daylight from the open door of the room plus the hallway ceiling light",
                takenBy = "SELF", held = "her phone"),
            "Дзеркало в коридорі, повний зріст, телефон у руці, джинси й бежевий светр; одна пара рук, правильне відображення."),
        PhotoEvalScene("street", "Вулиця", "Скинь фото з прогулянки",
            "Send a photo from your walk",
            brief("CANDID", "a quiet old-town street in late autumn, wet cobblestones, shop windows",
                "walking and glancing back over her shoulder", "mid-step, one hand in her coat pocket",
                "a long camel wool coat, a dark knit scarf, jeans and ankle boots", "three-quarter length from a few steps behind and to the side",
                time = "overcast late-autumn afternoon", lighting = "flat grey overcast daylight",
                hair = "loose, moved by the wind"),
            "Осіння вулиця старого міста, бруківка, пальто кольору кемел, природний крок, денне похмуре світло."),
        PhotoEvalScene("cafe", "Кафе", "Я бачу ти в кафе) покажи себе",
            "I see you are in a cafe, show yourself",
            brief("PORTRAIT", "a small cozy cafe by the window, a cup of cappuccino and a croissant on the table",
                "laughing at something mid-conversation", "sitting at the table, elbows resting on it",
                "a cream turtleneck sweater and small gold earrings", "waist-up across the table at her eye level",
                time = "late morning", lighting = "daylight from the cafe window beside her",
                held = "the cup"),
            "Кафе біля вікна, капучино, кремовий гольф, сміється природно, не позує."),
        PhotoEvalScene("sofa", "Диван", "Що робиш? скинь фото",
            "What are you doing? Send a photo",
            brief("CANDID", "her living room in the evening, a floor lamp on, a TV glow off frame",
                "watching a series with a blanket", "curled up on the sofa, legs tucked under her, leaning on the armrest",
                "a grey hoodie and black leggings", "full length of her on the sofa from the side of the room at sofa height",
                time = "evening", lighting = "warm light of the floor lamp and the blue TV glow",
                orientation = "landscape", hair = "in a messy bun"),
            "Вечір, вітальня, диван, підібгані ноги, плед, худі; тепле світло торшера, без зайвих кінцівок."),
        PhotoEvalScene("bathroom_mirror", "Ванна, дзеркало", "Скинь фото як ти збираєшся",
            "Send a photo of you getting ready",
            brief("MIRROR", "her small bathroom, mirror above the sink, toiletries on the shelf",
                "putting on mascara in front of the mirror", "leaning slightly toward the mirror",
                "a black ribbed tank top", "waist-up, her reflection and her back partly in the frame",
                time = "morning", lighting = "the bathroom mirror light above the sink",
                takenBy = "UNSEEN", held = "a mascara wand"),
            "Ванна, фарбує вії перед дзеркалом, чорна майка; відображення узгоджене з тілом."),
        PhotoEvalScene("full_body", "Повний зріст", "Покажи образ повністю, як ти сьогодні вдягнулась",
            "Show your whole outfit today",
            brief("FULL_BODY", "the entrance of her apartment building in daylight",
                "about to leave, adjusting her bag strap", "standing relaxed, one foot slightly forward",
                "a short black trench coat over a white shirt, straight blue jeans and white sneakers", "full length head to shoes from across the doorway at chest height",
                time = "noon", lighting = "bright overcast daylight in the doorway",
                held = "a small shoulder bag"),
            "Повний зріст біля під'їзду вдень: тренч, джинси, кеди; пропорції тіла природні, стопи в кадрі."),
    )
}
