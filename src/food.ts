// Keyword lookup from a food description to grams of carbohydrate, for the demo
// tab only. Every value is for one assumed serving, so it is approximate.
//
// `basis` records where a value comes from:
//  - "FDA <code>": carbohydrate per 100 g from 衛生福利部食品藥物管理署「食品營養
//    成分資料集」(https://data.fda.gov.tw, dataset 20, file dated 2026-10-05),
//    times a serving weight that is our own estimate (shown after ×).
//  - "估計": no source found; hand-written estimate.

interface Food {
  words: string[];
  carbs: number; // grams per serving
  unit: string;
  drink?: boolean; // 「無糖」「半糖」 apply
  basis?: string; // absent: 估計
}

/** A serving of `grams` of the food with FDA sample `code`, which has `per100` g carbohydrate per 100 g. */
function fda(words: string[], unit: string, code: string, per100: number, grams: number, drink?: boolean): Food {
  return { words, unit, drink, carbs: Math.round((per100 * grams) / 100), basis: `FDA ${code} ${per100}g/100g × ${grams}g` };
}

/** A serving with no public source. */
function guess(words: string[], unit: string, carbs: number, drink?: boolean): Food {
  return { words, unit, carbs, drink };
}

const FOODS: Food[] = [
  { words: ["便當"], carbs: 90, unit: "個" },
  { words: ["滷肉飯", "魯肉飯", "炒飯", "丼飯", "咖哩飯", "燴飯"], carbs: 80, unit: "份" },
  { words: ["白飯", "米飯", "糙米飯", "五穀飯", "飯"], carbs: 60, unit: "碗" },
  { words: ["飯糰"], carbs: 45, unit: "個" },
  { words: ["稀飯", "粥"], carbs: 30, unit: "碗" },
  { words: ["拉麵", "牛肉麵", "義大利麵", "烏龍麵", "陽春麵", "乾麵", "炒麵", "麵"], carbs: 70, unit: "碗" },
  { words: ["米粉", "冬粉", "粄條", "河粉"], carbs: 50, unit: "碗" },
  { words: ["水餃", "鍋貼", "煎餃"], carbs: 6, unit: "顆" },
  { words: ["小籠包"], carbs: 6, unit: "顆" },
  { words: ["蘿蔔糕"], carbs: 15, unit: "片" },
  { words: ["蛋餅"], carbs: 35, unit: "份" },
  { words: ["吐司", "土司"], carbs: 15, unit: "片" },
  { words: ["三明治"], carbs: 30, unit: "個" },
  { words: ["漢堡"], carbs: 35, unit: "個" },
  { words: ["麵包", "菠蘿麵包"], carbs: 35, unit: "個" },
  { words: ["饅頭"], carbs: 45, unit: "個" },
  { words: ["包子", "肉包"], carbs: 35, unit: "個" },
  { words: ["披薩", "比薩"], carbs: 30, unit: "片" },
  { words: ["薯條"], carbs: 40, unit: "份" },
  { words: ["雞排"], carbs: 25, unit: "片" },
  { words: ["地瓜", "番薯"], carbs: 35, unit: "條" },
  { words: ["玉米"], carbs: 30, unit: "根" },
  { words: ["馬鈴薯"], carbs: 30, unit: "顆" },
  { words: ["燕麥"], carbs: 30, unit: "碗" },
  { words: ["蛋糕"], carbs: 40, unit: "片" },
  { words: ["餅乾"], carbs: 20, unit: "份" },
  { words: ["巧克力"], carbs: 25, unit: "份" },
  { words: ["冰淇淋"], carbs: 25, unit: "球" },
  { words: ["豆花"], carbs: 35, unit: "碗" },
  { words: ["香蕉"], carbs: 25, unit: "根" },
  { words: ["蘋果"], carbs: 20, unit: "顆" },
  { words: ["芭樂"], carbs: 20, unit: "顆" },
  { words: ["橘子", "柳丁"], carbs: 15, unit: "顆" },
  { words: ["西瓜", "水果"], carbs: 20, unit: "份" },
  { words: ["珍珠奶茶", "珍奶"], carbs: 80, unit: "杯", drink: true },
  { words: ["奶茶"], carbs: 50, unit: "杯", drink: true },
  { words: ["紅茶", "綠茶", "冬瓜茶", "青茶"], carbs: 35, unit: "杯", drink: true },
  { words: ["可樂", "汽水"], carbs: 35, unit: "罐", drink: true },
  { words: ["果汁", "柳橙汁"], carbs: 30, unit: "杯", drink: true },
  { words: ["豆漿"], carbs: 20, unit: "杯", drink: true },
  { words: ["牛奶", "鮮奶"], carbs: 12, unit: "杯" },
  { words: ["拿鐵"], carbs: 15, unit: "杯" },
  { words: ["黑咖啡", "美式咖啡", "美式", "白開水", "開水", "無糖茶"], carbs: 0, unit: "杯" },
  { words: ["青菜", "蔬菜", "沙拉"], carbs: 8, unit: "份" },
  { words: ["豆腐", "雞蛋", "荷包蛋", "茶葉蛋", "滷蛋"], carbs: 3, unit: "份" },
  guess(["雞胸", "雞胸肉", "雞腿", "雞肉", "牛排", "牛肉", "豬排", "豬肉", "排骨", "魚", "鮭魚", "鮪魚", "蝦", "蝦仁"], "份", 0),
  // 飯、粥、麵
  guess(["雞肉飯", "肉燥飯", "焢肉飯", "爌肉飯"], "碗", 60),
  guess(["排骨飯", "雞腿飯", "燒臘飯", "牛肉飯"], "份", 90),
  guess(["油飯"], "碗", 60),
  fda(["米糕", "筒仔米糕"], "份", "R0500401", 35.5, 200),
  fda(["廣東粥", "皮蛋瘦肉粥"], "碗", "R0100101", 9.1, 400),
  guess(["八寶粥"], "碗", 45),
  guess(["地瓜粥", "小米粥"], "碗", 35),
  guess(["十穀飯", "雜糧飯", "紫米飯"], "碗", 60),
  guess(["壽司"], "個", 8),
  guess(["手卷"], "個", 25),
  fda(["米苔目"], "碗", "R1100601", 29.6, 200),
  fda(["板條", "面帕粄"], "碗", "R1100501", 29.2, 200),
  fda(["烏龍湯麵"], "碗", "R2001301", 28.2, 250),
  fda(["油麵", "涼麵"], "份", "R2001101", 31.2, 200),
  fda(["意麵", "鍋燒意麵"], "碗", "R2001101", 31.2, 220),
  fda(["麵線", "紅麵線"], "碗", "R1900201", 62.3, 60),
  guess(["蚵仔麵線", "大腸麵線"], "碗", 45),
  guess(["泡麵"], "包", 55),
  guess(["通心麵", "千層麵"], "份", 60),
  // 早餐、麵點、小吃
  fda(["燒餅"], "個", "R2700401", 51.1, 80),
  fda(["油條"], "根", "R3000101", 37.3, 50),
  fda(["蔥油餅", "蔥抓餅"], "份", "R2700101", 46.9, 100),
  fda(["蘿蔔絲餅", "菜頭粿"], "份", "R2700101", 46.9, 80),
  fda(["肉圓"], "顆", "R0700101", 27.3, 180),
  fda(["肉粽", "粽"], "顆", "R0400101", 30.7, 200),
  fda(["鹼粽"], "顆", "R0400201", 26.8, 100),
  fda(["湯圓", "花生湯圓", "芝麻湯圓", "紅豆湯圓"], "顆", "R0900201", 47.1, 20),
  fda(["燒賣"], "顆", "R2900101", 15.3, 30),
  fda(["春捲"], "條", "R3000201", 31.5, 60),
  guess(["潤餅"], "捲", 40),
  fda(["韭菜盒"], "個", "R2800101", 19.5, 150),
  fda(["水煎包"], "個", "R2800301", 25.2, 100),
  guess(["胡椒餅"], "個", 40),
  guess(["刈包"], "個", 40),
  guess(["碗粿"], "碗", 35),
  fda(["蚵仔煎"], "份", "R3000301", 19.7, 250),
  fda(["豬血糕", "米血糕", "米血"], "支", "R0600101", 37.8, 100),
  fda(["肉羹"], "碗", "R5900101", 18.9, 200),
  guess(["臭豆腐"], "份", 15),
  guess(["鹹酥雞", "鹽酥雞"], "份", 25),
  fda(["雞塊"], "塊", "R5500201", 12.6, 20),
  fda(["可樂餅"], "個", "R3100101", 19.8, 70),
  guess(["大阪燒"], "份", 45),
  guess(["章魚燒"], "顆", 5),
  guess(["大亨堡", "熱狗堡"], "個", 35),
  guess(["熱狗"], "支", 5),
  guess(["甜不辣", "黑輪"], "份", 20),
  guess(["貢丸"], "顆", 1),
  fda(["魚丸"], "顆", "R6100501", 10.7, 25),
  // 烘焙、點心、甜品
  fda(["飯糰三角", "三角飯糰", "御飯糰"], "個", "R0300101", 36.6, 110),
  fda(["菠蘿包"], "個", "Q1000801", 51.5, 80),
  fda(["肉鬆麵包"], "個", "Q1000501", 47.6, 90),
  fda(["紅豆麵包"], "個", "Q1000301", 47.7, 80),
  fda(["可頌"], "個", "Q0700101", 47.1, 60),
  guess(["貝果"], "個", 50),
  fda(["鬆餅"], "片", "Q0700501", 55.1, 60),
  guess(["雞蛋糕"], "份", 40),
  fda(["銅鑼燒"], "個", "Q0800201", 57.2, 70),
  fda(["車輪餅", "紅豆餅"], "個", "Q0400101", 42.3, 80),
  fda(["蛋塔"], "個", "Q0700301", 41.1, 60),
  fda(["甜甜圈"], "個", "Q1000701", 50.3, 60),
  fda(["鳳梨酥"], "個", "Q0500501", 62.0, 45),
  fda(["月餅"], "個", "Q0300201", 57.9, 60),
  fda(["綠豆椪", "綠豆凸"], "個", "Q0300301", 55.8, 70),
  fda(["太陽餅", "老婆餅"], "個", "Q0500101", 63.6, 60),
  fda(["麻糬", "大福"], "個", "Q0100501", 65.7, 40),
  fda(["蜂蜜蛋糕"], "片", "Q0900401", 47.4, 60),
  guess(["巧克力蛋糕"], "片", 40),
  fda(["蛋捲"], "根", "Q4100401", 55.5, 10),
  fda(["牛軋糖"], "顆", "Q6200501", 60.8, 10),
  fda(["羊羹"], "份", "Q2106101", 67.6, 40),
  fda(["布丁"], "個", "Q2102301", 17.3, 100),
  fda(["果凍"], "個", "Q2100301", 22.3, 100),
  fda(["仙草", "燒仙草"], "碗", "Q2100101", 3.7, 300),
  fda(["愛玉", "檸檬愛玉"], "碗", "Q2100501", 13.1, 300),
  guess(["紅豆湯"], "碗", 50),
  guess(["綠豆湯"], "碗", 40),
  guess(["花生湯"], "碗", 30),
  guess(["剉冰", "挫冰", "雪花冰", "芒果冰"], "碗", 60),
  guess(["冰棒", "雪糕"], "支", 20),
  fda(["芋圓", "地瓜圓"], "份", "R4100101", 52.1, 80),
  guess(["地瓜球"], "份", 40),
  fda(["洋芋片"], "包", "Q4200201", 55.8, 60),
  guess(["爆米花"], "份", 40),
  guess(["蘇打餅"], "包", 18),
  guess(["牛奶糖", "糖果"], "顆", 4),
  fda(["蜂蜜"], "匙", "N0700101", 81.5, 20),
  fda(["果醬", "花生醬"], "匙", "P1300301", 65.0, 20),
  // 水果
  fda(["番石榴"], "顆", "D1500301", 10.7, 200),
  fda(["鳳梨"], "份", "D1100201", 15.1, 100),
  fda(["芒果"], "份", "D2100403", 13.0, 150),
  fda(["葡萄"], "份", "D1700201", 16.6, 100),
  fda(["草莓"], "份", "D1400101", 9.3, 160),
  fda(["木瓜"], "份", "D0200103", 8.8, 150),
  fda(["奇異果"], "顆", "D0500201", 14.0, 100),
  fda(["水梨", "梨子"], "顆", "D3000201", 9.0, 200),
  fda(["水蜜桃"], "顆", "D2800101", 9.9, 150),
  fda(["蓮霧"], "顆", "D18001", 10.0, 100),
  fda(["哈密瓜"], "份", "D2000302", 6.9, 180),
  fda(["香瓜", "洋香瓜"], "份", "D2000301", 10.1, 150),
  fda(["葡萄柚"], "顆", "D3700401", 9.2, 300),
  fda(["文旦", "柚子"], "顆", "D3500101", 8.8, 300),
  fda(["荔枝"], "顆", "D22001", 16.5, 15),
  fda(["龍眼"], "顆", "D2300101", 18.0, 7),
  fda(["櫻桃"], "份", "D3300101", 19.1, 80),
  fda(["小番茄", "聖女番茄"], "份", "E7400401", 6.9, 200),
  fda(["蜜棗", "棗子"], "顆", "D2400307", 13.6, 100),
  fda(["柿子", "甜柿"], "顆", "D2700203", 12.7, 180),
  fda(["火龍果"], "份", "D0700201", 12.3, 130),
  fda(["百香果"], "顆", "D0400101", 21.3, 30),
  fda(["釋迦"], "顆", "D1200101", 26.6, 200),
  fda(["酪梨"], "份", "D0900101", 7.9, 100),
  fda(["葡萄乾", "果乾"], "份", "D1710101", 78.7, 20),
  // 根莖、穀類、豆、堅果
  fda(["芋頭"], "份", "B0500301", 28.1, 100),
  fda(["南瓜"], "份", "E6300103", 20.7, 100),
  fda(["山藥"], "份", "B0100203", 15.0, 100),
  fda(["水煮玉米粒", "玉米粒"], "份", "A0400401", 17.5, 85),
  guess(["玉米濃湯"], "碗", 20),
  guess(["酸辣湯"], "碗", 20),
  fda(["燕麥片", "麥片"], "份", "A0810101", 64.1, 40),
  fda(["毛豆"], "份", "H1100101", 12.5, 100),
  fda(["腰果", "堅果"], "份", "C0810101", 35.2, 20),
  fda(["地瓜葉"], "份", "E3100101", 4.4, 100),
  // 飲料
  fda(["米漿"], "杯", "R1300101", 13.7, 300, true),
  fda(["鹹豆漿"], "碗", "R5000301", 1.7, 300),
  fda(["多多綠茶", "養樂多綠"], "杯", "O0702701", 11.0, 500, true),
  guess(["奶綠", "鮮奶茶"], "杯", 45, true),
  guess(["紅茶拿鐵"], "杯", 30, true),
  fda(["養樂多", "多多", "乳酸飲料"], "瓶", "O0702901", 11.0, 100),
  fda(["優酪乳"], "瓶", "L0316101", 13.6, 200),
  guess(["優格"], "杯", 15),
  fda(["木瓜牛奶"], "杯", "L1000201", 7.7, 500, true),
  guess(["香蕉牛奶"], "杯", 40, true),
  fda(["可可", "熱可可", "巧克力牛奶"], "杯", "L1000101", 11.6, 300, true),
  fda(["運動飲料", "舒跑"], "瓶", "O0703301", 7.0, 600),
  fda(["啤酒"], "罐", "R9900102", 8.9, 330),
  guess(["三合一咖啡"], "杯", 15),
  guess(["蔬果汁"], "杯", 30, true),
  guess(["甘蔗汁"], "杯", 90, true),
  // 菜餚（醣量低）
  guess(["滷味"], "份", 15),
  guess(["火鍋", "麻辣鍋"], "份", 30),
  guess(["三杯雞"], "份", 5),
  guess(["麻婆豆腐"], "份", 8),
  guess(["蒸蛋"], "份", 2),
  guess(["小黃瓜", "高麗菜", "花椰菜"], "份", 5),
];

/** Every keyword in the table (for tests). */
export const FOOD_WORDS: string[] = FOODS.flatMap((food) => food.words);

const DIGITS: Record<string, number> = { 半: 0.5, 一: 1, 二: 2, 兩: 2, 三: 3, 四: 4, 五: 5, 六: 6, 七: 7, 八: 8, 九: 9 };
const COUNT = /(\d+(?:\.\d+)?|[半一二兩三四五六七八九]?十[一二三四五六七八九]?|[半一二兩三四五六七八九])\s*(?:大|中|小)?\s*(?:碗|個|顆|片|杯|份|根|條|罐|瓶|球|塊|盒|支|串|包|捲|匙|粒|盤)?/;

function toNumber(text: string): number {
  if (/^\d/.test(text)) return Number(text);
  const ten = text.indexOf("十");
  if (ten < 0) return DIGITS[text]!;
  return (ten ? DIGITS[text[0]!]! : 1) * 10 + (DIGITS[text[ten + 1] ?? ""] ?? 0);
}

// Words that describe a food without being one: amounts, sizes, sugar and ice,
// cooking methods, meals and fillers. Stripped before a leftover counts as unknown.
const MODIFIERS = new RegExp(
  [
    "[無半少微全正]糖|正常冰|[去少微多]冰|常溫|[冰熱溫](?:的|$)|^[冰熱溫]",
    `${COUNT.source}(?:多|半)?`,
    "特?[大中小](?:碗|個|顆|片|杯|份|根|條|罐|瓶|盤)?",
    "早餐|午餐|晚餐|宵夜|點心|今天|剛剛|[吃喝]了?|一些|一點|有點",
    "水煮|清蒸|紅燒|涼拌|[烤煎炸滷蒸煮炒燙拌的了和加跟配與]",
  ].join("|"),
  "g",
);

// Dishes whose name can follow a flavour or filling: 「玉米蛋餅」 is one 蛋餅.
const DISH = /(?:蛋餅|吐司|土司|三明治|漢堡|飯糰|麵包|沙拉|炒飯)$/;

/** What is left of `text` once modifiers and punctuation are gone. */
function meaningful(text: string): string {
  return text.replace(MODIFIERS, " ").replace(/[^\p{L}\p{N}]+/gu, " ").trim();
}

export interface FoodItem {
  name: string;
  count: number;
  unit: string;
  carbs: number; // grams for all servings
  basis: string; // "FDA …", "估計" or "直接輸入"
}

export interface FoodEstimate {
  items: FoodItem[];
  total: number;
  unknown: string[]; // parts not recognised; the caller asks the user for grams
  source: "keyword" | "ai"; // which estimator produced this
}

/** Replaceable estimator, so an AI-backed one can be dropped in later. */
export type CarbEstimator = (text: string) => Promise<FoodEstimate>;


export function estimateCarbs(input: string): FoodEstimate {
  const items: FoodItem[] = [];
  const unknown: string[] = [];
  const words = FOODS.flatMap((food) => food.words.map((word) => ({ word, food }))).sort((a, b) => b.word.length - a.word.length);

  for (const part of input.slice(0, 200).split(/[,，、。;；+＋\n]|加上|還有|配上|加|和|跟|配/).map((s) => s.trim()).filter(Boolean)) {
    // 「醣 60」「60g」: the number is the answer.
    const direct = part.match(/^(?:醣類?|碳水)\s*(\d+(?:\.\d+)?)\s*(?:g|克)?$/i) ?? part.match(/^(\d+(?:\.\d+)?)\s*(?:g|克)(?:的?(?:醣類?|碳水))?$/i);
    if (direct) {
      items.push({ name: "直接輸入", count: 1, unit: "份", carbs: Math.round(Number(direct[1])), basis: "直接輸入" });
      continue;
    }
    // Every keyword in the part, longest first; matched text is blanked so hits never overlap.
    let left = part;
    const hits: { word: string; food: Food; at: number }[] = [];
    for (const { word, food } of words) {
      for (let at = left.indexOf(word); at >= 0; at = left.indexOf(word, at + 1)) {
        // 「雞肉飯糰」 is a 飯糰 with a filling, not 雞肉飯.
        if (word.endsWith("飯") && left[at + word.length] === "糰") continue;
        hits.push({ word, food, at });
        left = left.slice(0, at) + "\0".repeat(word.length) + left.slice(at + word.length);
      }
    }
    if (!hits.length) {
      if (meaningful(part)) unknown.push(part);
      continue;
    }
    hits.sort((a, b) => a.at - b.at);
    // gaps[i] is the text before hit i; the last one follows the final hit.
    const gaps = hits.map((h, i) => part.slice(i ? hits[i - 1]!.at + hits[i - 1]!.word.length : 0, h.at));
    gaps.push(part.slice(hits.at(-1)!.at + hits.at(-1)!.word.length));
    unknown.push(...gaps.map(meaningful).filter(Boolean));

    // A food written straight onto a dish name is its filling: not counted on its own.
    const filling: boolean[] = [];
    for (let i = hits.length - 2; i >= 0; i--) {
      const [hit, next] = [hits[i]!, hits[i + 1]!];
      filling[i] = !gaps[i + 1] && !hit.food.drink && !DISH.test(hit.word) && (filling[i + 1] || DISH.test(next.word));
    }
    // What was written before a filling (a count, a size) belongs to the dish.
    filling.forEach((_, i) => {
      if (filling[i]) gaps[i + 1] = gaps[i]!;
    });

    hits.forEach((hit, i) => {
      if (filling[i]) return;
      // A count or size is written before its food, or after the last one.
      const around = i === hits.length - 1 ? `${gaps[i]} ${gaps[i + 1]}` : gaps[i]!;
      const rest = around.replace(/[無半少微全正]糖|去冰|少冰|微冰/g, " "); // 「半糖」 is not half a cup
      const counted = rest.match(COUNT);
      const count = counted ? toNumber(counted[1]!) : 1;
      let each = hit.food.carbs;
      if (/大/.test(rest)) each *= 1.3;
      else if (/小/.test(rest)) each *= 0.7;
      if (hit.food.drink) {
        if (/無糖/.test(part)) each *= hit.word.includes("珍") ? 0.5 : 0.1;
        else if (/半糖|少糖|微糖/.test(part)) each *= 0.7;
      }
      items.push({ name: hit.word, count, unit: hit.food.unit, carbs: Math.round(each * count), basis: hit.food.basis ?? "估計" });
    });
  }

  return { items, total: items.reduce((sum, item) => sum + item.carbs, 0), unknown, source: "keyword" };
}

/** The default estimator: the keyword table above, no network. */
export const keywordEstimator: CarbEstimator = async (text) => estimateCarbs(text);
