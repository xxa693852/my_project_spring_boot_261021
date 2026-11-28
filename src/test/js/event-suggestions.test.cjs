const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { pathToFileURL } = require("node:url");
const { spawn } = require("node:child_process");

const staticDir = path.resolve(__dirname, "../../main/resources/static");
const chrome = process.env.CHROME_PATH || [
    "C:/Program Files/Google/Chrome/Application/chrome.exe",
    "C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe"
].find(candidate => fs.existsSync(candidate));

// 載入實際 HTML、CSS、JS 到無介面 Chrome；API 回應由測試控制，不連接正式後端。
// 驗證中文輸入、請求先後順序、條件保留與鍵盤操作，並產生 target 下的畫面預覽。
test("活動建議處理分詞、輸入法、舊回應、篩選、鍵盤與手機寬度", {
    skip: !chrome && "需要 Chrome 或 Edge", timeout: 60000
}, async () => {
    const html = fs.readFileSync(path.join(staticDir, "events.html"), "utf8");
    const form = html.slice(html.indexOf('<form id="event-search"'), html.indexOf('</form>') + 7);
    const source = fs.readFileSync(path.join(staticDir, "search-suggestions.js"), "utf8")
        + "\n" + fs.readFileSync(path.join(staticDir, "event-suggestions.js"), "utf8");
    const css = ["site.css", "event-search.css"].map(name =>
        fs.readFileSync(path.join(staticDir, name), "utf8")).join("\n");
    const folder = path.resolve(__dirname, "../../../target/event-suggestions-browser-test");
    fs.mkdirSync(folder, { recursive: true });
    const fixture = `<!DOCTYPE html><html lang="zh-Hant"><meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <style>${css}
        .page { width: 390px; max-width: 100%; margin-left: 0; }
        </style><main class="page">${form}</main><pre id="result">RUNNING</pre>
        <script>
        // 保存每次請求，測試可刻意讓舊請求較晚回傳，驗證 revision 的保護。
        const requests = [];
        // 只接管 300ms 的防抖計時器，由 flush() 手動觸發，避免測試依賴實際打字速度。
        const nativeSetTimeout = window.setTimeout;
        let scheduled;
        window.setTimeout = (callback, delay) => {
            if (delay === 300) { scheduled = callback; return 123456; }
            return nativeSetTimeout(callback, delay);
        };
        const nativeClearTimeout = window.clearTimeout;
        window.clearTimeout = id => {
            if (id === 123456) scheduled = null;
            else nativeClearTimeout(id);
        };
        window.fetch = (url, options) => new Promise(resolve => { requests.push({url, options, resolve}); });
        function check(value, message) { if (!value) throw new Error(message); }
        async function settle() { for (let i = 0; i < 5; i++) await Promise.resolve(); }
        </script><script>${source}</script><script>
        async function run() {
            const form = document.getElementById("event-search");
            const input = form.elements.q;
            const panel = document.getElementById("event-suggestions");
            const list = document.getElementById("event-suggestion-list");
            const all = document.getElementById("event-suggestion-all");
            function type(value) { input.value = value; input.dispatchEvent(new Event("input", { bubbles: true })); }
            function flush() { const callback = scheduled; scheduled = null; if (callback) callback(); }
            function key(target, value) { target.dispatchEvent(new KeyboardEvent("keydown", {key: value, bubbles: true, cancelable: true})); }
            function respond(index, events, totalEvents = events.length, ok = true) {
                requests[index].resolve({ ok, json: async () => ({ events, totalEvents }) });
            }
            input.focus();
            input.dispatchEvent(new CompositionEvent("compositionstart"));
            type("失"); flush();
            check(requests.length === 0, "輸入法選字期間不可查詢");
            input.value = "失落 礦坑";
            input.dispatchEvent(new CompositionEvent("compositionend"));
            flush();
            check(requests.length === 1, "完成選字應查詢一次");
            check(new URL(requests[0].url, location.href).searchParams.get("q") === "失落 礦坑", "傳送完整關鍵字");
            type("番茄"); flush();
            check(requests[0].options.signal.aborted, "新輸入應取消前次請求");
            respond(1, [{ id: 42, title: "蕃茄 <img src=x>", location: "台北" }], 9);
            await settle();
            check(!panel.hidden && list.children.length === 1, "顯示最新結果");
            check(!list.querySelector("img"), "標題只能作為文字顯示");
            check(list.querySelector("a").href.endsWith("/event-detail.html?id=42"), "活動連結");
            check(new URL(all.href).searchParams.get("q") === "番茄", "查看全部保留關鍵字");
            input.dispatchEvent(new Event("change", {bubbles: true}));
            check(!panel.hidden && !scheduled, "文字失焦的 change 不可取消建議連結");
            respond(0, [{id: 1, title: "舊回應", location: "舊地點"}]);
            await settle();
            check(list.textContent.includes("蕃茄"), "舊回應不得覆蓋新結果");
            key(input, "ArrowDown");
            check(document.activeElement === list.querySelector("a"), "向下選擇活動");
            key(document.activeElement, "Escape");
            check(panel.hidden && document.activeElement === input && !scheduled, "Escape 關閉並回到輸入框");
            form.elements.beginnerOnly.checked = true;
            form.elements.from.value = "2026-12-01";
            form.elements.through.value = "2026-12-31";
            form.elements.availableOnly.checked = true;
            form.elements.beginnerOnly.dispatchEvent(new Event("change", {bubbles: true})); flush();
            const params = new URL(requests[2].url, location.href).searchParams;
            check(params.get("beginnerOnly") === "true" && params.get("availableOnly") === "true", "保留勾選條件");
            check(params.get("from") === "2026-12-01" && params.get("through") === "2026-12-31", "保留日期");
            respond(2, []); await settle();
            check(!panel.hidden && all.hidden && !list.children.length, "無結果訊息");
            type(" "); flush();
            check(panel.hidden && requests.length === 3, "空白不發出查詢");
            type("礦坑"); flush(); respond(3, [], 0, false); await settle();
            check(panel.hidden, "建議失敗不阻擋原本搜尋");
            // 管理頁使用自動產生面板與回呼；驗證點選、查看全部及 reset 都能使用。
            const dynamicForm = document.createElement("form");
            dynamicForm.innerHTML = '<div class="event-keyword-field"><input id="dynamic-query" type="search"></div>';
            document.body.append(dynamicForm);
            const dynamicInput = dynamicForm.querySelector("input");
            let selected = false;
            let allSelected = false;
            let allowed = true;
            DndSearchSuggestions.attach({
                form: dynamicForm, input: dynamicInput, enabled: () => allowed,
                parameters: () => new URLSearchParams({query: dynamicInput.value}),
                async load() { return { total: 1, items: [{label: "會員建議", select() {selected = true;}}] }; },
                onAll() { allSelected = true; }
            });
            dynamicInput.focus();
            dynamicInput.value = "會員";
            dynamicInput.dispatchEvent(new Event("input", {bubbles: true})); flush(); await settle();
            const dynamicPanel = document.getElementById("dynamic-query-suggestions");
            check(!dynamicPanel.hidden, "自動建立建議面板");
            dynamicPanel.querySelector("li a").click();
            check(selected && dynamicPanel.hidden, "建議項目執行原頁回呼");
            dynamicInput.dispatchEvent(new Event("input", {bubbles: true})); flush(); await settle();
            dynamicPanel.querySelector(".search-suggestion-all").click();
            check(allSelected && dynamicPanel.hidden, "查看全部執行原頁搜尋");
            dynamicInput.dispatchEvent(new Event("input", {bubbles: true})); flush(); await settle();
            dynamicForm.reset();
            check(dynamicPanel.hidden, "清除條件會關閉建議");
            allowed = false;
            dynamicInput.value = "不可查詢";
            dynamicInput.dispatchEvent(new Event("input", {bubbles: true}));
            check(!scheduled, "權限或操作狀態不允許時不排程");
            dynamicForm.remove();
            input.focus();
            type("失落"); flush();
            respond(4, Array.from({length: 6}, (_, id) => ({id, title: "失落的礦坑" + "長標題".repeat(30), location: "台北"})), 20);
            await settle();
            check(list.children.length === 6 && !all.hidden, "顯示六筆及查看全部");
            check(!panel.hidden, "完成查詢應保持建議開啟");
            // 在真實排版引擎中量測 390px 容器，DOM 資料正確不代表畫面一定沒有溢出。
            const page = document.querySelector(".page");
            check(page.scrollWidth <= page.clientWidth + 1, "390px 容器不可橫向爆框");
            document.getElementById("result").textContent = "PASS";
        }
        // 等載入完成再操作焦點，避免瀏覽器初次取得焦點時影響測試的輸入事件順序。
        window.addEventListener("load", () => nativeSetTimeout(() => {
            run().catch(error => { document.getElementById("result").textContent = "FAIL " + error.stack; });
        }, 0));
        </script></html>`;
    const fixturePath = path.join(folder, "fixture.html");
    fs.writeFileSync(fixturePath, fixture);
    const output = await new Promise((resolve, reject) => {
        const child = spawn(chrome, ["--headless=new", "--no-first-run", "--no-default-browser-check",
            "--disable-background-networking", "--window-size=1280,900", "--hide-scrollbars",
            "--user-data-dir=" + path.join(folder, "profile"), "--dump-dom",
            "--screenshot=" + path.join(folder, "preview.png"), "--virtual-time-budget=5000",
            pathToFileURL(fixturePath).href], { windowsHide: true });
        let stdout = "", stderr = "";
        child.stdout.on("data", data => { stdout += data; });
        child.stderr.on("data", data => { stderr += data; });
        const timer = setTimeout(() => { child.kill(); reject(new Error("瀏覽器驗證逾時")); }, 45000);
        child.on("error", error => { clearTimeout(timer); reject(error); });
        child.on("close", code => { clearTimeout(timer); resolve({ code, stdout, stderr }); });
    });
    assert.equal(output.code, 0, output.stderr);
    assert.match(output.stdout, /<pre id="result">PASS<\/pre>/);
});
