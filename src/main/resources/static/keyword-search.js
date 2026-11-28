window.DndKeywordSearch = (() => {
    let synonyms = [];
    let loading;
    async function ready() {
        if (!loading) {
            loading = (async () => {
                const response = await fetch("/events/search-synonyms");
                if (!response.ok) throw new Error("無法載入搜尋詞彙，請重試。");
                const result = await response.json();
                if (!Array.isArray(result) || result.some(group => !Array.isArray(group)
                        || group.some(term => typeof term !== "string" || !term))) {
                    throw new Error("搜尋詞彙格式錯誤。");
                }
                synonyms = result;
            })();
        }
        try {
            await loading;
        } catch (error) {
            loading = null; // 載入失敗可以按原頁的重新載入重試，不默默使用不同的搜尋規則。
            throw error;
        }
    }
    function groups(keyword) {
        const result = [];
        for (const term of keyword.trim().toLowerCase().split(/\s+/u)) {
            if (!term) continue;
            const alternatives = [term];
            for (const spellings of synonyms) {
                // 與 Java 一樣：遍歷副本，新增到 alternatives，讓後續詞組能繼續替換。
                for (const candidate of [...alternatives]) {
                    for (const spelling of spellings) {
                        if (!candidate.includes(spelling)) continue;
                        for (const replacement of spellings) {
                            const expanded = candidate.replaceAll(spelling, replacement);
                            if (!alternatives.includes(expanded)) alternatives.push(expanded);
                        }
                    }
                }
            }
            result.push(alternatives);
        }
        return result;
    }
    function matches(fields, keywordGroups) {
        const normalized = fields.map(value => (value || "").toLowerCase());
        // 每組都要找到一個符合的寫法；欄位之間可分別符合不同的詞，空詞組代表不限制。
        for (const alternatives of keywordGroups) {
            let found = false;
            for (const term of alternatives) {
                for (const field of normalized) {
                    if (field.includes(term)) found = true;
                }
            }
            if (!found) return false;
        }
        return true;
    }
    return { ready, groups, matches };
})();
