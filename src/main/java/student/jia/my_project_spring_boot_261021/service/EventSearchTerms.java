package student.jia.my_project_spring_boot_261021.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 空白分詞與已知同義寫法；不推測同音字，也不自動拆解沒有空白的中文。 */
public final class EventSearchTerms {
    // 新增同義詞時，將確定意思相同的寫法放在同一組。
    private static final List<List<String>> SYNONYMS = List.of(
            List.of("d&d", "dnd", "龍與地下城"),
            List.of("桌遊", "桌上遊戲"),
            List.of("番茄", "蕃茄"));

    // 這個類別只提供 static 工具方法，不需要建立物件。
    private EventSearchTerms() {
    }

    /**
     * 將使用者輸入整理成 Repository 可使用的搜尋詞組，本方法不查詢資料庫。
     * 處理順序：整段文字 → 去除頭尾空白、檢查長度 → 轉小寫、依空白拆詞
     * → 每個詞建立自己的 alternatives → 加入已知同義寫法 → 收集到 groups → 回傳。
     *
     * 例如輸入「失落 番茄」，回傳 [[失落], [番茄, 蕃茄]]。
     * 外層各組都必須符合（AND）；內層的不同寫法符合其中一個即可（OR）。
     * static 讓 Service 可以直接呼叫 EventSearchTerms.groups(keyword)。
     *
     * @param keyword 使用者輸入的整段文字，可以是 null 或空白
     * @return 外層是不同搜尋詞，內層是該詞可接受的寫法；沒有關鍵字時回傳空清單
     * @throws IllegalArgumentException 去除頭尾空白後超過 100 個 Java 字串長度單位時拋出；
     *         例外往上傳至既有 GlobalExceptionHandler，轉成 HTTP 400 回應
     */
    public static List<List<String>> groups(String keyword) {
        return groups(keyword, 100, true);
    }

    // 我的報名在瀏覽器內篩選；只公開詞彙對照，讓前後端共用同一份設定，不回傳會員資料。
    public static List<List<String>> synonyms() {
        return SYNONYMS;
    }

    // 會員搜尋沿用 254 字上限，並關閉活動同義詞；其他分詞步驟與活動搜尋相同。
    public static List<List<String>> groups(String keyword, int maxLength, boolean expandSynonyms) {
        // groups 是「大清單裡放小清單」；目前先準備空結果，逐詞整理後再加入。
        List<List<String>> groups = new ArrayList<>();
        // 沒有傳 q 時可能收到 null；先回傳，避免後面呼叫 strip() 發生空指標例外。
        // Repository 收到空清單就不加關鍵字限制，公開狀態、日期等限制仍照常套用。
        if (keyword == null) {
            return groups;
        }
        // strip() 只去掉頭尾空白，保留中間空白，供後面的 split() 分詞。
        String normalized = keyword.strip();
        if (normalized.length() > maxLength) {
            throw new IllegalArgumentException("搜尋關鍵字最多 " + maxLength + " 字。");
        }
        // Locale.ROOT 讓英文大小寫轉換不依賴電腦語系，中文不受影響。
        // 正規表示式中的 (?U) 啟用 UNICODE_CHARACTER_CLASS，辨識半形、全形空白及換行。
        // Java 字串的兩個反斜線傳入正規表示式後是一個；s 代表空白字元，+ 代表連續一個以上。
        // 「失落   礦坑」會拆成 [失落, 礦坑]；沒有空白的「失落礦坑」仍然是一個詞。
        String[] terms = normalized.toLowerCase(Locale.ROOT).split("(?U)\\s+");
        for (String term : terms) {
            // continue 只跳過這次迴圈；例如整段輸入為空白時，不建立空的搜尋條件。
            if (term.isBlank()) {
                continue;
            }
            // alternatives 是「目前這一個詞」的小清單；先保留原詞，即使沒有同義詞也能搜尋。
            List<String> alternatives = new ArrayList<>();
            alternatives.add(term);
            // synonyms 每次代表一整組已知寫法，例如 [番茄, 蕃茄]。
            List<List<String>> synonymGroups = List.of();
            if (expandSynonyms) {
                synonymGroups = SYNONYMS;
            }
            for (List<String> synonyms : synonymGroups) {
                // 建立獨立副本：遍歷 current，新增到 alternatives，避免邊遍歷同一個 ArrayList 邊新增。
                // 每組都重新複製，讓下一組也能處理前一組已產生的寫法。
                List<String> current = new ArrayList<>(alternatives);
                // candidate 是待檢查的完整文字（番茄冒險）；spelling 是組內某個寫法（番茄）。
                for (String candidate : current) {
                    for (String spelling : synonyms) {
                        // 用 contains 而非 equals，才能替換「番茄冒險」裡面的「番茄」。
                        if (candidate.contains(spelling)) {
                            for (String replacement : synonyms) {
                                // replacement 依序取同組寫法；例如產生「番茄冒險」與「蕃茄冒險」。
                                // replace() 回傳新字串，不修改 candidate，所以用 expanded 接住結果。
                                String expanded = candidate.replace(spelling, replacement);
                                // 原詞或先前產生的寫法可能已存在，避免重複加入。
                                if (!alternatives.contains(expanded)) {
                                    alternatives.add(expanded);
                                }
                            }
                        }
                    }
                }
            }
            // 一個詞整理完成，才把小清單加入大清單。
            // List 的 contains 會比較內容與順序；完全相同的詞組只放一次，例如「失落 失落」。
            if (!groups.contains(alternatives)) {
                groups.add(alternatives);
            }
        }
        // Service 接住這個結果，再交給 Repository 組合實際查詢。
        return groups;
    }
}
// 整段搜尋文字
//     ↓ 去除頭尾空白、檢查長度
//     ↓ 轉小寫、依空白拆詞
//     ↓ 每個詞建立自己的 alternatives
//     ↓ 加入已知同義寫法
//     ↓ 將各個 alternatives 放進 groups
// 回傳搜尋詞組