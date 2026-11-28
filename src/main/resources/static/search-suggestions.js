// 所有搜尋頁共用防抖、中文選字、舊回應檢查與鍵盤互動，各頁只提供查詢與選取方式。
window.DndSearchSuggestions = {
    attach(options) {
        const form = options.form;
        const input = options.input;
        // 公開頁沿用靜態 HTML；其他頁依搜尋框 ID 建立獨立面板，避免不同頁的 ID 或資料互相混用。
        const panel = options.panel || document.createElement("div");
        const list = options.list || document.createElement("ul");
        const status = options.status || document.createElement("p");
        const all = options.all || document.createElement("a");
        if (!options.panel) {
            panel.id = input.id + "-suggestions";
            panel.className = "event-suggestions";
            panel.hidden = true;
            status.setAttribute("role", "status");
            list.setAttribute("aria-label", "搜尋建議");
            all.textContent = "查看全部搜尋結果";
            all.className = "search-suggestion-all";
            panel.append(status, list, all);
            input.parentElement.append(panel);
        }
        input.setAttribute("aria-controls", panel.id);
        input.setAttribute("aria-expanded", "false");
        // timer 延遲查詢；controller 取消 fetch；revision 防止舊回應；composing 記錄選字狀態。
        let timer;
        let controller;
        let revision = 0;
        let composing = false;

        // 隱藏建議並讓舊工作失效；不清空輸入框，也不改變原本表單的搜尋功能。
        function close() {
            clearTimeout(timer);
            // 即使請求來不及取消，load() 也會透過版本比對忽略舊回應。
            revision++;
            if (controller) controller.abort();
            panel.hidden = true;
            input.setAttribute("aria-expanded", "false");
        }

        // 讀取畫面「當下」的輸入，交由各頁整理成 URLSearchParams 或本機篩選物件。
        // 不沿用載入頁面時的 URL，因為使用者可能尚未按搜尋就先改了日期或勾選條件。
        function parameters() {
            return options.parameters();
        }

        // 每頁提供自己的資料來源；共用元件只處理互動，不判斷管理員或會員權限。

        async function load(currentRevision) {
            if (options.enabled && !options.enabled()) return;
            const params = parameters();
            controller = new AbortController();
            try {
                const result = await options.load(params, controller.signal);
                // 舊請求即使來不及取消，也不能覆蓋最新結果。
                if (currentRevision !== revision) return;
                if (options.enabled && !options.enabled()) { close(); return; }
                if (!Array.isArray(result.items) || !Number.isInteger(result.total)) {
                    throw new Error("建議格式錯誤");
                }
                // 清掉上一批結果，再建立最多 6 個建議項目；點選行為由各頁提供。
                list.replaceChildren();
                for (const itemData of result.items.slice(0, 6)) {
                    const item = document.createElement("li");
                    const link = document.createElement("a");
                    // href 用於公開活動詳情；管理頁使用回呼選取，不導向公開頁或改變權限範圍。
                    link.href = itemData.href || "#";
                    // 名稱與補充資訊分開呈現，原本的 label 保留為完整提示文字。
                    // 一律用 textContent，避免把使用者填寫的活動名稱或姓名當成 HTML。
                    link.title = itemData.label;
                    const title = document.createElement("span");
                    title.className = "suggestion-title";
                    title.textContent = itemData.title || itemData.label;
                    link.append(title);
                    if (itemData.detail) {
                        const detail = document.createElement("span");
                        detail.className = "suggestion-detail";
                        detail.textContent = itemData.detail;
                        link.append(detail);
                    }
                    if (itemData.select) {
                        link.addEventListener("click", event => {
                            event.preventDefault();
                            close();
                            itemData.select();
                        });
                    }
                    item.append(link);
                    list.append(item);
                }
                status.textContent = result.total === 0
                    ? "沒有符合目前條件的結果，可試試用空白分隔關鍵字。"
                    : "找到 " + result.total + " 筆結果，先顯示 " + list.children.length + " 筆。";
                // Enter 仍由原表單搜尋；這個連結則把相同條件帶到完整結果頁。
                all.href = options.allHref ? options.allHref(params) : "#";
                all.hidden = result.total === 0;
                panel.hidden = false;
                input.setAttribute("aria-expanded", "true");
            } catch (error) {
                // 網路失敗、格式錯誤或取消請求都會進入這裡；只關閉本次有效的建議。
                // 不在前端拋出 Java Exception；Java 的條件驗證錯誤由後端既有 ExceptionHandler 回應。
                // 建議查詢失敗時，仍可使用原本的搜尋按鈕。
                if (currentRevision === revision) close();
            }
        }

        // 每次輸入先取消舊排程；連續打字只會在最後停頓 300 毫秒後查詢一次（防抖）。
        function schedule() {
            close();
            // 選字中、沒有文字或表單欄位不合法時不查詢；checkValidity() 檢查原有欄位限制。
            if (composing || input.disabled || !input.value.trim() || !form.checkValidity()
                    || (options.enabled && !options.enabled())) return;
            const currentRevision = revision;
            timer = setTimeout(() => load(currentRevision), 300);
        }

        // 中文輸入法選字時可能連續產生 input；完成選字後再排程，避免查詢未完成的拼音。
        input.addEventListener("compositionstart", () => { composing = true; close(); });
        input.addEventListener("compositionend", () => { composing = false; schedule(); });
        form.addEventListener("input", schedule);
        form.addEventListener("change", event => {
            // 搜尋文字已由 input 處理；失焦產生的 change 不應關閉正要點選的建議。
            if (event.target !== input) schedule();
        });
        // 回到搜尋框時重新查詢；送出表單則關閉建議，繼續原有的頁面搜尋流程。
        input.addEventListener("focus", schedule);
        form.addEventListener("submit", close);
        // 點清單外或把鍵盤焦點移出搜尋框與建議區時關閉；點建議內的連結則保留導航操作。
        document.addEventListener("pointerdown", event => {
            if (!panel.contains(event.target) && event.target !== input) close();
        });
        form.addEventListener("focusout", event => {
            if (event.relatedTarget !== input && !panel.contains(event.relatedTarget)) close();
        });
        // 上下鍵在活動連結與「查看全部」之間移動，Enter 使用連結本身的預設導航行為。
        // 箭頭函式是前端 JavaScript 的事件回呼，與 Java 的寫法規範分開。
        form.addEventListener("keydown", event => {
            if (event.isComposing || composing) return;
            if (event.key === "Escape") {
                close();
                if (panel.contains(event.target)) input.focus();
                // focus 會重新排程，Escape 應維持關閉。
                close();
                return;
            }
            if (panel.hidden || !["ArrowDown", "ArrowUp"].includes(event.key)) return;
            // 排除 hidden 的「查看全部」；index = -1 代表目前焦點還在輸入框。
            const links = Array.from(panel.querySelectorAll("a")).filter(link => !link.hidden);
            if (!links.length) return;
            const index = links.indexOf(document.activeElement);
            if (event.target !== input && index < 0) return;
            // 避免上下鍵同時觸發輸入框游標或頁面捲動，再移動焦點。
            event.preventDefault();
            const next = event.key === "ArrowDown" ? index + 1 : index - 1;
            if (next < 0 || next >= links.length) {
                input.focus();
            } else {
                links[next].focus();
            }
        });

        // 管理頁與我的報名在原頁套用搜尋；公開頁則使用真正的結果頁連結。
        if (options.onAll) {
            all.addEventListener("click", event => {
                event.preventDefault();
                close();
                options.onAll();
            });
        }
        form.addEventListener("reset", close);
        return { close, refresh: schedule };
    }
};
