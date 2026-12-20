import { describe, expect, test } from "bun:test";
import { estimateCarbs, FOOD_WORDS, keywordEstimator } from "../src/food.ts";

describe("food keywords", () => {
  test("counts, units and drink sugar levels", () => {
    expect(estimateCarbs("一碗白飯加珍奶半糖").items.map((i) => i.carbs)).toEqual([60, 56]);
    expect(estimateCarbs("水餃10顆").total).toBe(60);
    expect(estimateCarbs("十二顆水餃").total).toBe(72);
    expect(estimateCarbs("半個便當").total).toBe(45);
    expect(estimateCarbs("兩片吐司、無糖豆漿").total).toBe(32);
    expect(estimateCarbs("大碗牛肉麵").total).toBe(91);
  });

  test("longest keyword wins, direct grams, unknown words", () => {
    expect(estimateCarbs("滷肉飯").items[0]!.name).toBe("滷肉飯");
    expect(estimateCarbs("醣 45").total).toBe(45);
    expect(estimateCarbs("60g").total).toBe(60);
    const r = estimateCarbs("香蕉和佛跳牆");
    expect(r.total).toBe(25);
    expect(r.unknown).toEqual(["佛跳牆"]);
    expect(estimateCarbs("").items).toEqual([]);
  });
});

describe("partial matches", () => {
  test("every food in one part is counted", () => {
    const r = estimateCarbs("雞胸沙拉");
    expect(r.items.map((i) => [i.name, i.carbs])).toEqual([["沙拉", 8]]);
    expect(r.unknown).toEqual([]);
    expect(estimateCarbs("雞胸和沙拉").items.map((i) => i.name)).toEqual(["雞胸", "沙拉"]);
  });

  test("a food written onto a dish name is its filling", () => {
    const names = (text: string) => estimateCarbs(text).items.map((i) => i.name);
    expect(names("玉米蛋餅")).toEqual(["蛋餅"]);
    expect(names("玉米加蛋餅")).toEqual(["玉米", "蛋餅"]);
    expect(names("牛肉麵")).toEqual(["牛肉麵"]);
    expect(estimateCarbs("兩個鮪魚玉米蛋餅").total).toBe(70);
  });

  test("leftover food text is unknown", () => {
    const r = estimateCarbs("酪梨佛跳牆沙拉");
    expect(r.items.map((i) => i.name)).toEqual(["酪梨", "沙拉"]);
    expect(r.unknown).toEqual(["佛跳牆"]);
  });

  test("amounts and modifiers are not unknown", () => {
    for (const text of ["一個便當", "大碗牛肉麵", "珍奶半糖去冰", "烤雞胸沙拉", "午餐吃了一碗白飯", "熱的拿鐵", "紅茶、少冰", "雞胸和沙拉加一個飯糰"]) {
      expect([text, estimateCarbs(text).unknown]).toEqual([text, []]);
    }
  });
});

describe("food table", () => {
  test("every keyword resolves to itself, once", () => {
    expect(new Set(FOOD_WORDS).size).toBe(FOOD_WORDS.length);
    for (const word of FOOD_WORDS) {
      const r = estimateCarbs(word);
      expect([word, r.items.map((i) => [i.name, i.count]), r.unknown]).toEqual([word, [[word, 1]], []]);
    }
  });

  test("added foods", () => {
    const cases: Record<string, number> = {
      雞腿飯: 90, 廣東粥: 36, 燒餅: 41, 油條: 19, 肉圓: 49, "湯圓5顆": 45, 花生湯圓: 9, 三角飯糰: 40,
      可頌: 28, 鳳梨酥: 28, "兩個蛋塔": 50, 布丁: 17, 仙草: 11, 洋芋片: 33, 葡萄: 17, 火龍果: 16,
      地瓜葉: 4, 鹹豆漿: 5, 運動飲料: 42, "啤酒2罐": 58, "豬血糕一支": 38, "三合一咖啡": 15, 紅豆湯: 50,
    };
    for (const [text, carbs] of Object.entries(cases)) expect([text, estimateCarbs(text).total]).toEqual([text, carbs]);
  });

  test("source fields and the estimator interface", async () => {
    const r = await keywordEstimator("燒餅、白飯、醣 10、佛跳牆");
    expect(r.source).toBe("keyword");
    expect(r.items.map((i) => i.basis)).toEqual(["FDA R2700401 51.1g/100g × 80g", "估計", "直接輸入"]);
    expect(r.unknown).toEqual(["佛跳牆"]);
  });
});

test("a rice ball named after a rice dish is still a rice ball", () => {
  for (const name of ["雞肉飯糰", "牛肉飯糰", "排骨飯糰"]) {
    expect(estimateCarbs(name)).toMatchObject({ total: 45, unknown: [] });
  }
  expect(estimateCarbs("雞肉飯").total).toBe(60);
});
