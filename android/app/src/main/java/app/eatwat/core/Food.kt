package app.eatwat.core

// Keyword lookup from a food description to grams of carbohydrate, for the forecast
// demo only. The per-serving values are rough hand-written estimates.
// Port of the web version (src/food.ts); keep the two tables the same.

private class Food(val words: List<String>, val carbs: Double, val unit: String, val drink: Boolean = false) // carbs: grams per serving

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
    Food(listOf("雞腿", "雞胸", "牛排", "豬排", "魚", "豆腐", "雞蛋", "荷包蛋", "茶葉蛋", "滷蛋"), 3.0, "份"),
)

// Longest word first, so 「白飯」 wins over 「飯」.
private val WORDS = FOODS.flatMap { food -> food.words.map { it to food } }.sortedByDescending { it.first.length }

private val DIGITS = mapOf('半' to 0.5, '一' to 1.0, '二' to 2.0, '兩' to 2.0, '三' to 3.0, '四' to 4.0, '五' to 5.0, '六' to 6.0, '七' to 7.0, '八' to 8.0, '九' to 9.0)
private val COUNT = Regex("""(\d+(?:\.\d+)?|[半一二兩三四五六七八九]?十[一二三四五六七八九]?|[半一二兩三四五六七八九])\s*(?:大|中|小)?\s*(?:碗|個|顆|片|杯|份|根|條|罐|瓶|球|塊|盒)?""")
private val SPLIT = Regex("[,，、。;；+＋\\n]|加上|還有|配上|加|和|跟|配")
private val DIRECT_FIRST = Regex("""^(?:醣類?|碳水)\s*(\d+(?:\.\d+)?)\s*(?:g|克)?$""", RegexOption.IGNORE_CASE)
private val DIRECT_GRAMS = Regex("""^(\d+(?:\.\d+)?)\s*(?:g|克)(?:的?(?:醣類?|碳水))?$""", RegexOption.IGNORE_CASE)
private val SUGAR_WORDS = Regex("[無半少微全正]糖|去冰|少冰|微冰")

private fun toNumber(text: String): Double {
    if (text.first().isDigit()) return text.toDouble()
    val ten = text.indexOf('十')
    if (ten < 0) return DIGITS.getValue(text[0])
    return (if (ten > 0) DIGITS.getValue(text[0]) else 1.0) * 10 + (text.getOrNull(ten + 1)?.let { DIGITS[it] } ?: 0.0)
}

data class FoodItem(val name: String, val count: Double, val unit: String, val carbs: Int) // carbs: grams for all servings

data class FoodEstimate(val items: List<FoodItem>, val total: Int, val unknown: List<String>)

/** Same rounding as JavaScript's Math.round for the values seen here. */
private fun jsRound(v: Double): Int = Math.floor(v + 0.5).toInt()

fun estimateCarbs(input: String): FoodEstimate {
    val items = mutableListOf<FoodItem>()
    val unknown = mutableListOf<String>()

    for (part in input.take(200).split(SPLIT).map { it.trim() }.filter { it.isNotEmpty() }) {
        // 「醣 60」「60g」: the number is the answer.
        val direct = DIRECT_FIRST.find(part) ?: DIRECT_GRAMS.find(part)
        if (direct != null) {
            items += FoodItem("直接輸入", 1.0, "份", jsRound(direct.groupValues[1].toDouble()))
            continue
        }
        val hit = WORDS.firstOrNull { part.contains(it.first) }
        if (hit == null) {
            unknown += part
            continue
        }
        val (word, food) = hit
        val rest = part.replaceFirst(word, " ").replace(SUGAR_WORDS, " ") // 「半糖」 is not half a cup
        val count = COUNT.find(rest)?.let { toNumber(it.groupValues[1]) } ?: 1.0
        var each = food.carbs
        if ('大' in rest) each *= 1.3
        else if ('小' in rest) each *= 0.7
        if (food.drink) {
            if ("無糖" in part) each *= if ('珍' in word) 0.5 else 0.1
            else if (Regex("半糖|少糖|微糖").containsMatchIn(part)) each *= 0.7
        }
        items += FoodItem(word, count, food.unit, jsRound(each * count))
    }

    return FoodEstimate(items, items.sumOf { it.carbs }, unknown)
}
