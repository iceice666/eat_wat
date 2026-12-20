package app.eatwat.core

// Keyword lookup from a food description to grams of carbohydrate. Every value
// is for one assumed serving, so it is approximate.
// Port of the web version (src/food.ts); keep the two tables the same, in the same order.
//
// `basis` records where a value comes from:
//  - "FDA <code>": carbohydrate per 100 g from 衛生福利部食品藥物管理署「食品營養
//    成分資料集」(https://data.fda.gov.tw, dataset 20, file dated 2026-10-05),
//    times a serving weight that is our own estimate (shown after ×).
//  - "估計": no source found; hand-written estimate.

private class Food(
    val words: List<String>,
    val carbs: Double, // grams per serving
    val unit: String,
    val drink: Boolean = false, // 「無糖」「半糖」 apply
    val basis: String? = null, // null: 估計
)

/** A number as JavaScript prints it: 62.0 is "62". */
private fun jsNumber(v: Double): String = if (v == Math.rint(v)) v.toLong().toString() else v.toString()

/** A serving of [grams] of the food with FDA sample [code], which has [per100] g carbohydrate per 100 g. */
private fun fda(words: List<String>, unit: String, code: String, per100: Double, grams: Int, drink: Boolean = false) =
    Food(words, jsRound(per100 * grams / 100).toDouble(), unit, drink, "FDA $code ${jsNumber(per100)}g/100g × ${grams}g")

/** A serving with no public source. */
private fun guess(words: List<String>, unit: String, carbs: Int, drink: Boolean = false) = Food(words, carbs.toDouble(), unit, drink)

private val FOODS = listOf(
    Food(listOf("便當"), 90.0, "個"),
    Food(listOf("滷肉飯", "魯肉飯", "炒飯", "丼飯", "咖哩飯", "燴飯"), 80.0, "份"),
    Food(listOf("白飯", "米飯", "糙米飯", "五穀飯", "飯"), 60.0, "碗"),
    Food(listOf("飯糰"), 45.0, "個"),
    Food(listOf("稀飯", "粥"), 30.0, "碗"),
    Food(listOf("拉麵", "牛肉麵", "義大利麵", "烏龍麵", "陽春麵", "乾麵", "炒麵", "麵"), 70.0, "碗"),
    Food(listOf("米粉", "冬粉", "粄條", "河粉"), 50.0, "碗"),
    Food(listOf("水餃", "鍋貼", "煎餃"), 6.0, "顆"),
    Food(listOf("小籠包"), 6.0, "顆"),
    Food(listOf("蘿蔔糕"), 15.0, "片"),
    Food(listOf("蛋餅"), 35.0, "份"),
    Food(listOf("吐司", "土司"), 15.0, "片"),
    Food(listOf("三明治"), 30.0, "個"),
    Food(listOf("漢堡"), 35.0, "個"),
    Food(listOf("麵包", "菠蘿麵包"), 35.0, "個"),
    Food(listOf("饅頭"), 45.0, "個"),
    Food(listOf("包子", "肉包"), 35.0, "個"),
    Food(listOf("披薩", "比薩"), 30.0, "片"),
    Food(listOf("薯條"), 40.0, "份"),
    Food(listOf("雞排"), 25.0, "片"),
    Food(listOf("地瓜", "番薯"), 35.0, "條"),
    Food(listOf("玉米"), 30.0, "根"),
    Food(listOf("馬鈴薯"), 30.0, "顆"),
    Food(listOf("燕麥"), 30.0, "碗"),
    Food(listOf("蛋糕"), 40.0, "片"),
    Food(listOf("餅乾"), 20.0, "份"),
    Food(listOf("巧克力"), 25.0, "份"),
    Food(listOf("冰淇淋"), 25.0, "球"),
    Food(listOf("豆花"), 35.0, "碗"),
    Food(listOf("香蕉"), 25.0, "根"),
    Food(listOf("蘋果"), 20.0, "顆"),
    Food(listOf("芭樂"), 20.0, "顆"),
    Food(listOf("橘子", "柳丁"), 15.0, "顆"),
    Food(listOf("西瓜", "水果"), 20.0, "份"),
    Food(listOf("珍珠奶茶", "珍奶"), 80.0, "杯", drink = true),
    Food(listOf("奶茶"), 50.0, "杯", drink = true),
    Food(listOf("紅茶", "綠茶", "冬瓜茶", "青茶"), 35.0, "杯", drink = true),
    Food(listOf("可樂", "汽水"), 35.0, "罐", drink = true),
    Food(listOf("果汁", "柳橙汁"), 30.0, "杯", drink = true),
    Food(listOf("豆漿"), 20.0, "杯", drink = true),
    Food(listOf("牛奶", "鮮奶"), 12.0, "杯"),
    Food(listOf("拿鐵"), 15.0, "杯"),
    Food(listOf("黑咖啡", "美式咖啡", "美式", "白開水", "開水", "無糖茶"), 0.0, "杯"),
    Food(listOf("青菜", "蔬菜", "沙拉"), 8.0, "份"),
    Food(listOf("豆腐", "雞蛋", "荷包蛋", "茶葉蛋", "滷蛋"), 3.0, "份"),
    guess(listOf("雞胸", "雞胸肉", "雞腿", "雞肉", "牛排", "牛肉", "豬排", "豬肉", "排骨", "魚", "鮭魚", "鮪魚", "蝦", "蝦仁"), "份", 0),
    // 飯、粥、麵
    guess(listOf("雞肉飯", "肉燥飯", "焢肉飯", "爌肉飯"), "碗", 60),
    guess(listOf("排骨飯", "雞腿飯", "燒臘飯", "牛肉飯"), "份", 90),
    guess(listOf("油飯"), "碗", 60),
    fda(listOf("米糕", "筒仔米糕"), "份", "R0500401", 35.5, 200),
    fda(listOf("廣東粥", "皮蛋瘦肉粥"), "碗", "R0100101", 9.1, 400),
    guess(listOf("八寶粥"), "碗", 45),
    guess(listOf("地瓜粥", "小米粥"), "碗", 35),
    guess(listOf("十穀飯", "雜糧飯", "紫米飯"), "碗", 60),
    guess(listOf("壽司"), "個", 8),
    guess(listOf("手卷"), "個", 25),
    fda(listOf("米苔目"), "碗", "R1100601", 29.6, 200),
    fda(listOf("板條", "面帕粄"), "碗", "R1100501", 29.2, 200),
    fda(listOf("烏龍湯麵"), "碗", "R2001301", 28.2, 250),
    fda(listOf("油麵", "涼麵"), "份", "R2001101", 31.2, 200),
    fda(listOf("意麵", "鍋燒意麵"), "碗", "R2001101", 31.2, 220),
    fda(listOf("麵線", "紅麵線"), "碗", "R1900201", 62.3, 60),
    guess(listOf("蚵仔麵線", "大腸麵線"), "碗", 45),
    guess(listOf("泡麵"), "包", 55),
    guess(listOf("通心麵", "千層麵"), "份", 60),
    // 早餐、麵點、小吃
    fda(listOf("燒餅"), "個", "R2700401", 51.1, 80),
    fda(listOf("油條"), "根", "R3000101", 37.3, 50),
    fda(listOf("蔥油餅", "蔥抓餅"), "份", "R2700101", 46.9, 100),
    fda(listOf("蘿蔔絲餅", "菜頭粿"), "份", "R2700101", 46.9, 80),
    fda(listOf("肉圓"), "顆", "R0700101", 27.3, 180),
    fda(listOf("肉粽", "粽"), "顆", "R0400101", 30.7, 200),
    fda(listOf("鹼粽"), "顆", "R0400201", 26.8, 100),
    fda(listOf("湯圓", "花生湯圓", "芝麻湯圓", "紅豆湯圓"), "顆", "R0900201", 47.1, 20),
    fda(listOf("燒賣"), "顆", "R2900101", 15.3, 30),
    fda(listOf("春捲"), "條", "R3000201", 31.5, 60),
    guess(listOf("潤餅"), "捲", 40),
    fda(listOf("韭菜盒"), "個", "R2800101", 19.5, 150),
    fda(listOf("水煎包"), "個", "R2800301", 25.2, 100),
    guess(listOf("胡椒餅"), "個", 40),
    guess(listOf("刈包"), "個", 40),
    guess(listOf("碗粿"), "碗", 35),
    fda(listOf("蚵仔煎"), "份", "R3000301", 19.7, 250),
    fda(listOf("豬血糕", "米血糕", "米血"), "支", "R0600101", 37.8, 100),
    fda(listOf("肉羹"), "碗", "R5900101", 18.9, 200),
    guess(listOf("臭豆腐"), "份", 15),
    guess(listOf("鹹酥雞", "鹽酥雞"), "份", 25),
    fda(listOf("雞塊"), "塊", "R5500201", 12.6, 20),
    fda(listOf("可樂餅"), "個", "R3100101", 19.8, 70),
    guess(listOf("大阪燒"), "份", 45),
    guess(listOf("章魚燒"), "顆", 5),
    guess(listOf("大亨堡", "熱狗堡"), "個", 35),
    guess(listOf("熱狗"), "支", 5),
    guess(listOf("甜不辣", "黑輪"), "份", 20),
    guess(listOf("貢丸"), "顆", 1),
    fda(listOf("魚丸"), "顆", "R6100501", 10.7, 25),
    // 烘焙、點心、甜品
    fda(listOf("飯糰三角", "三角飯糰", "御飯糰"), "個", "R0300101", 36.6, 110),
    fda(listOf("菠蘿包"), "個", "Q1000801", 51.5, 80),
    fda(listOf("肉鬆麵包"), "個", "Q1000501", 47.6, 90),
    fda(listOf("紅豆麵包"), "個", "Q1000301", 47.7, 80),
    fda(listOf("可頌"), "個", "Q0700101", 47.1, 60),
    guess(listOf("貝果"), "個", 50),
    fda(listOf("鬆餅"), "片", "Q0700501", 55.1, 60),
    guess(listOf("雞蛋糕"), "份", 40),
    fda(listOf("銅鑼燒"), "個", "Q0800201", 57.2, 70),
    fda(listOf("車輪餅", "紅豆餅"), "個", "Q0400101", 42.3, 80),
    fda(listOf("蛋塔"), "個", "Q0700301", 41.1, 60),
    fda(listOf("甜甜圈"), "個", "Q1000701", 50.3, 60),
    fda(listOf("鳳梨酥"), "個", "Q0500501", 62.0, 45),
    fda(listOf("月餅"), "個", "Q0300201", 57.9, 60),
    fda(listOf("綠豆椪", "綠豆凸"), "個", "Q0300301", 55.8, 70),
    fda(listOf("太陽餅", "老婆餅"), "個", "Q0500101", 63.6, 60),
    fda(listOf("麻糬", "大福"), "個", "Q0100501", 65.7, 40),
    fda(listOf("蜂蜜蛋糕"), "片", "Q0900401", 47.4, 60),
    guess(listOf("巧克力蛋糕"), "片", 40),
    fda(listOf("蛋捲"), "根", "Q4100401", 55.5, 10),
    fda(listOf("牛軋糖"), "顆", "Q6200501", 60.8, 10),
    fda(listOf("羊羹"), "份", "Q2106101", 67.6, 40),
    fda(listOf("布丁"), "個", "Q2102301", 17.3, 100),
    fda(listOf("果凍"), "個", "Q2100301", 22.3, 100),
    fda(listOf("仙草", "燒仙草"), "碗", "Q2100101", 3.7, 300),
    fda(listOf("愛玉", "檸檬愛玉"), "碗", "Q2100501", 13.1, 300),
    guess(listOf("紅豆湯"), "碗", 50),
    guess(listOf("綠豆湯"), "碗", 40),
    guess(listOf("花生湯"), "碗", 30),
    guess(listOf("剉冰", "挫冰", "雪花冰", "芒果冰"), "碗", 60),
    guess(listOf("冰棒", "雪糕"), "支", 20),
    fda(listOf("芋圓", "地瓜圓"), "份", "R4100101", 52.1, 80),
    guess(listOf("地瓜球"), "份", 40),
    fda(listOf("洋芋片"), "包", "Q4200201", 55.8, 60),
    guess(listOf("爆米花"), "份", 40),
    guess(listOf("蘇打餅"), "包", 18),
    guess(listOf("牛奶糖", "糖果"), "顆", 4),
    fda(listOf("蜂蜜"), "匙", "N0700101", 81.5, 20),
    fda(listOf("果醬", "花生醬"), "匙", "P1300301", 65.0, 20),
    // 水果
    fda(listOf("番石榴"), "顆", "D1500301", 10.7, 200),
    fda(listOf("鳳梨"), "份", "D1100201", 15.1, 100),
    fda(listOf("芒果"), "份", "D2100403", 13.0, 150),
    fda(listOf("葡萄"), "份", "D1700201", 16.6, 100),
    fda(listOf("草莓"), "份", "D1400101", 9.3, 160),
    fda(listOf("木瓜"), "份", "D0200103", 8.8, 150),
    fda(listOf("奇異果"), "顆", "D0500201", 14.0, 100),
    fda(listOf("水梨", "梨子"), "顆", "D3000201", 9.0, 200),
    fda(listOf("水蜜桃"), "顆", "D2800101", 9.9, 150),
    fda(listOf("蓮霧"), "顆", "D18001", 10.0, 100),
    fda(listOf("哈密瓜"), "份", "D2000302", 6.9, 180),
    fda(listOf("香瓜", "洋香瓜"), "份", "D2000301", 10.1, 150),
    fda(listOf("葡萄柚"), "顆", "D3700401", 9.2, 300),
    fda(listOf("文旦", "柚子"), "顆", "D3500101", 8.8, 300),
    fda(listOf("荔枝"), "顆", "D22001", 16.5, 15),
    fda(listOf("龍眼"), "顆", "D2300101", 18.0, 7),
    fda(listOf("櫻桃"), "份", "D3300101", 19.1, 80),
    fda(listOf("小番茄", "聖女番茄"), "份", "E7400401", 6.9, 200),
    fda(listOf("蜜棗", "棗子"), "顆", "D2400307", 13.6, 100),
    fda(listOf("柿子", "甜柿"), "顆", "D2700203", 12.7, 180),
    fda(listOf("火龍果"), "份", "D0700201", 12.3, 130),
    fda(listOf("百香果"), "顆", "D0400101", 21.3, 30),
    fda(listOf("釋迦"), "顆", "D1200101", 26.6, 200),
    fda(listOf("酪梨"), "份", "D0900101", 7.9, 100),
    fda(listOf("葡萄乾", "果乾"), "份", "D1710101", 78.7, 20),
    // 根莖、穀類、豆、堅果
    fda(listOf("芋頭"), "份", "B0500301", 28.1, 100),
    fda(listOf("南瓜"), "份", "E6300103", 20.7, 100),
    fda(listOf("山藥"), "份", "B0100203", 15.0, 100),
    fda(listOf("水煮玉米粒", "玉米粒"), "份", "A0400401", 17.5, 85),
    guess(listOf("玉米濃湯"), "碗", 20),
    guess(listOf("酸辣湯"), "碗", 20),
    fda(listOf("燕麥片", "麥片"), "份", "A0810101", 64.1, 40),
    fda(listOf("毛豆"), "份", "H1100101", 12.5, 100),
    fda(listOf("腰果", "堅果"), "份", "C0810101", 35.2, 20),
    fda(listOf("地瓜葉"), "份", "E3100101", 4.4, 100),
    // 飲料
    fda(listOf("米漿"), "杯", "R1300101", 13.7, 300, true),
    fda(listOf("鹹豆漿"), "碗", "R5000301", 1.7, 300),
    fda(listOf("多多綠茶", "養樂多綠"), "杯", "O0702701", 11.0, 500, true),
    guess(listOf("奶綠", "鮮奶茶"), "杯", 45, true),
    guess(listOf("紅茶拿鐵"), "杯", 30, true),
    fda(listOf("養樂多", "多多", "乳酸飲料"), "瓶", "O0702901", 11.0, 100),
    fda(listOf("優酪乳"), "瓶", "L0316101", 13.6, 200),
    guess(listOf("優格"), "杯", 15),
    fda(listOf("木瓜牛奶"), "杯", "L1000201", 7.7, 500, true),
    guess(listOf("香蕉牛奶"), "杯", 40, true),
    fda(listOf("可可", "熱可可", "巧克力牛奶"), "杯", "L1000101", 11.6, 300, true),
    fda(listOf("運動飲料", "舒跑"), "瓶", "O0703301", 7.0, 600),
    fda(listOf("啤酒"), "罐", "R9900102", 8.9, 330),
    guess(listOf("三合一咖啡"), "杯", 15),
    guess(listOf("蔬果汁"), "杯", 30, true),
    guess(listOf("甘蔗汁"), "杯", 90, true),
    // 菜餚（醣量低）
    guess(listOf("滷味"), "份", 15),
    guess(listOf("火鍋", "麻辣鍋"), "份", 30),
    guess(listOf("三杯雞"), "份", 5),
    guess(listOf("麻婆豆腐"), "份", 8),
    guess(listOf("蒸蛋"), "份", 2),
    guess(listOf("小黃瓜", "高麗菜", "花椰菜"), "份", 5),
)

/** Every keyword in the table (for tests). */
val FOOD_WORDS: List<String> = FOODS.flatMap { it.words }

// Longest word first, so 「白飯」 wins over 「飯」. The sort is stable, as on the web.
private val WORDS = FOODS.flatMap { food -> food.words.map { it to food } }.sortedByDescending { it.first.length }

private val DIGITS = mapOf('半' to 0.5, '一' to 1.0, '二' to 2.0, '兩' to 2.0, '三' to 3.0, '四' to 4.0, '五' to 5.0, '六' to 6.0, '七' to 7.0, '八' to 8.0, '九' to 9.0)
// JavaScript's \s, which also matches the full-width space a Chinese keyboard types; Java's \s does not.
private const val SPACE = """[\t\n\u000B\f\r \u00A0\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u3000\uFEFF]"""
private val COUNT = Regex("""(\d+(?:\.\d+)?|[半一二兩三四五六七八九]?十[一二三四五六七八九]?|[半一二兩三四五六七八九])$SPACE*(?:大|中|小)?$SPACE*(?:碗|個|顆|片|杯|份|根|條|罐|瓶|球|塊|盒|支|串|包|捲|匙|粒|盤)?""")
private val SPLIT = Regex("[,，、。;；+＋\\n]|加上|還有|配上|加|和|跟|配")
private val DIRECT_FIRST = Regex("""^(?:醣類?|碳水)$SPACE*(\d+(?:\.\d+)?)$SPACE*(?:g|克)?$""", RegexOption.IGNORE_CASE)
private val DIRECT_GRAMS = Regex("""^(\d+(?:\.\d+)?)$SPACE*(?:g|克)(?:的?(?:醣類?|碳水))?$""", RegexOption.IGNORE_CASE)
private val SUGAR_WORDS = Regex("[無半少微全正]糖|去冰|少冰|微冰")
private val LESS_SUGAR = Regex("半糖|少糖|微糖")

// Words that describe a food without being one: amounts, sizes, sugar and ice,
// cooking methods, meals and fillers. Stripped before a leftover counts as unknown.
private val MODIFIERS = Regex(
    listOf(
        "[無半少微全正]糖|正常冰|[去少微多]冰|常溫|[冰熱溫](?:的|$)|^[冰熱溫]",
        "${COUNT.pattern}(?:多|半)?",
        "特?[大中小](?:碗|個|顆|片|杯|份|根|條|罐|瓶|盤)?",
        "早餐|午餐|晚餐|宵夜|點心|今天|剛剛|[吃喝]了?|一些|一點|有點",
        "水煮|清蒸|紅燒|涼拌|[烤煎炸滷蒸煮炒燙拌的了和加跟配與]",
    ).joinToString("|"),
)

// Dishes whose name can follow a flavour or filling: 「玉米蛋餅」 is one 蛋餅.
private val DISH = Regex("(?:蛋餅|吐司|土司|三明治|漢堡|飯糰|麵包|沙拉|炒飯)$")
private val NOT_TEXT = Regex("""[^\p{L}\p{N}]+""")

/** What is left of [text] once modifiers and punctuation are gone. */
private fun meaningful(text: String): String = text.replace(MODIFIERS, " ").replace(NOT_TEXT, " ").trim()

private fun toNumber(text: String): Double {
    if (text.first().isDigit()) return text.toDouble()
    val ten = text.indexOf('十')
    if (ten < 0) return DIGITS.getValue(text[0])
    return (if (ten > 0) DIGITS.getValue(text[0]) else 1.0) * 10 + (text.getOrNull(ten + 1)?.let { DIGITS[it] } ?: 0.0)
}

/** [carbs]: grams for all servings. [basis]: "FDA …", "估計" or "直接輸入". */
data class FoodItem(val name: String, val count: Double, val unit: String, val carbs: Int, val basis: String)

/** [unknown]: parts not recognised; the caller asks the user for grams. */
data class FoodEstimate(val items: List<FoodItem>, val total: Int, val unknown: List<String>) {
    /** Nothing but zeros beside words it cannot read says nothing about the meal. */
    val usable: Boolean get() = items.isNotEmpty() && (total > 0 || unknown.isEmpty())
}

/** Same rounding as JavaScript's Math.round for the values seen here. */
private fun jsRound(v: Double): Int = Math.floor(v + 0.5).toInt()

private class FoodHit(val word: String, val food: Food, val at: Int)

fun estimateCarbs(input: String): FoodEstimate {
    val items = mutableListOf<FoodItem>()
    val unknown = mutableListOf<String>()

    for (part in input.take(200).split(SPLIT).map { it.trim() }.filter { it.isNotEmpty() }) {
        // 「醣 60」「60g」: the number is the answer.
        val direct = DIRECT_FIRST.find(part) ?: DIRECT_GRAMS.find(part)
        if (direct != null) {
            items += FoodItem("直接輸入", 1.0, "份", jsRound(direct.groupValues[1].toDouble()), "直接輸入")
            continue
        }
        // Every keyword in the part, longest first; matched text is blanked so hits never overlap.
        var left = part
        val hits = mutableListOf<FoodHit>()
        for ((word, food) in WORDS) {
            var at = left.indexOf(word)
            while (at >= 0) {
                // 「雞肉飯糰」 is a 飯糰 with a filling, not 雞肉飯.
                if (!(word.endsWith("飯") && left.getOrNull(at + word.length) == '糰')) {
                    hits += FoodHit(word, food, at)
                    left = left.substring(0, at) + "\u0000".repeat(word.length) + left.substring(at + word.length)
                }
                at = left.indexOf(word, at + 1)
            }
        }
        if (hits.isEmpty()) {
            if (meaningful(part).isNotEmpty()) unknown += part
            continue
        }
        hits.sortBy { it.at }
        // gaps[i] is the text before hit i; the last one follows the final hit.
        val gaps = hits.mapIndexed { i, h -> part.substring(if (i > 0) hits[i - 1].at + hits[i - 1].word.length else 0, h.at) }.toMutableList()
        gaps += part.substring(hits.last().at + hits.last().word.length)
        unknown += gaps.map(::meaningful).filter { it.isNotEmpty() }

        // A food written straight onto a dish name is its filling: not counted on its own.
        val filling = BooleanArray(hits.size)
        for (i in hits.size - 2 downTo 0) {
            val (hit, next) = hits[i] to hits[i + 1]
            filling[i] = gaps[i + 1].isEmpty() && !hit.food.drink && !DISH.containsMatchIn(hit.word) &&
                (filling[i + 1] || DISH.containsMatchIn(next.word))
        }
        // What was written before a filling (a count, a size) belongs to the dish.
        for (i in 0 until hits.size - 1) if (filling[i]) gaps[i + 1] = gaps[i]

        hits.forEachIndexed { i, hit ->
            if (filling[i]) return@forEachIndexed
            // A count or size is written before its food, or after the last one.
            val around = if (i == hits.size - 1) "${gaps[i]} ${gaps[i + 1]}" else gaps[i]
            val rest = around.replace(SUGAR_WORDS, " ") // 「半糖」 is not half a cup
            val count = COUNT.find(rest)?.let { toNumber(it.groupValues[1]) } ?: 1.0
            var each = hit.food.carbs
            if ('大' in rest) each *= 1.3
            else if ('小' in rest) each *= 0.7
            if (hit.food.drink) {
                if ("無糖" in part) each *= if ('珍' in hit.word) 0.5 else 0.1
                else if (LESS_SUGAR.containsMatchIn(part)) each *= 0.7
            }
            items += FoodItem(hit.word, count, hit.food.unit, jsRound(each * count), hit.food.basis ?: "估計")
        }
    }

    return FoodEstimate(items, items.sumOf { it.carbs }, unknown)
}
