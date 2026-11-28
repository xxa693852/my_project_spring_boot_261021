const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const staticDir = path.resolve(__dirname, "../../main/resources/static");
const read = name => fs.readFileSync(path.join(staticDir, name), "utf8");

async function keywordSearch() {
    const context = vm.createContext({ window: {}, fetch: async url => {
        assert.equal(url, "/events/search-synonyms");
        return { ok: true, json: async () => [["d&d", "dnd", "龍與地下城"], ["桌遊", "桌上遊戲"], ["番茄", "蕃茄"]] };
    }});
    vm.runInContext(read("keyword-search.js"), context);
    await context.window.DndKeywordSearch.ready();
    return context.window.DndKeywordSearch;
}

test("個人報名分詞與後端規則一致，保留全形空白、詞序及特殊符號", async () => {
    const search = await keywordSearch();
    const fields = ["失落的礦坑 蕃茄 DND", "台北 桌上遊戲 100%_!"];
    for (const keyword of ["失落 礦坑", "礦坑　失落", "番茄 台北", "D&D 桌遊", "100%_!", " "]) {
        assert.equal(search.matches(fields, search.groups(keyword)), true, keyword);
    }
    for (const keyword of ["失落礦坑", "失絡", "台北 不存在", "100%%"]) {
        assert.equal(search.matches(fields, search.groups(keyword)), false, keyword);
    }
});

test("活動管理建議使用管理員 API、可修改篩選及原頁搜尋", async () => {
    let options;
    let applied = 0;
    const form = { elements: { keyword: { value: "失落 礦坑" }, editableOnly: { checked: true } } };
    const controller = new AbortController();
    const context = vm.createContext({ URLSearchParams, searchForm: form, busy: false,
        DndSearchSuggestions: { attach: value => { options = value; } },
        applySearch: () => { applied++; },
        DndAdmin: { request: async (url, config) => {
            assert.match(url, /^\/admin\/events\/page\?/);
            assert.equal(config.signal, controller.signal);
            assert.equal(config.cache, "no-store");
            const params = new URL(url, "http://localhost").searchParams;
            assert.equal(params.get("keyword"), "失落 礦坑");
            assert.equal(params.get("editableOnly"), "true");
            return { ok: true, json: async () => ({ totalEvents: 12, events: [
                { title: "失落的礦坑", location: "台北", hostName: "主持人" }
            ] }) };
        }}
    });
    const source = read("admin-events.js");
    vm.runInContext(source.slice(source.indexOf("const adminEventSuggestions ="),
        source.indexOf('searchForm.addEventListener("submit"')), context);
    const result = await options.load(options.parameters(), controller.signal);
    assert.equal(result.total, 12);
    assert.match(result.items[0].label, /主持人/);
    result.items[0].select();
    assert.equal(form.elements.keyword.value, "失落的礦坑");
    assert.equal(applied, 1);
    context.busy = true;
    assert.equal(options.enabled(), false);
});

test("會員建議只用管理員請求，選取開啟詳情，查看全部保留輸入", async () => {
    let options;
    let opened;
    let refreshed;
    const input = { value: "王小明 example" };
    const form = {};
    const context = vm.createContext({ URLSearchParams, busy: false, query: "",
        management: { hidden: false },
        document: { getElementById: id => id === "member-search" ? form : input },
        DndSearchSuggestions: { attach: value => { options = value; } },
        openDetails: id => { opened = id; }, refresh: page => { refreshed = page; },
        DndAdmin: { request: async (url, config) => {
            assert.match(url, /^\/admin\/members\?/);
            assert.equal(config.cache, "no-store");
            assert.equal(new URL(url, "http://localhost").searchParams.get("query"), "王小明 example");
            return { ok: true, json: async () => ({ totalElements: 1, items: [
                { id: 7, name: "王小明", account: "player", email: "player@example.test" }
            ] }) };
        }}
    });
    const source = read("admin-members.js");
    vm.runInContext(source.slice(source.indexOf("const memberSearchForm ="),
        source.indexOf('document.getElementById("member-search").addEventListener("submit"')), context);
    const result = await options.load(options.parameters());
    result.items[0].select();
    assert.equal(opened, 7);
    options.onAll();
    assert.equal(context.query, input.value);
    assert.equal(refreshed, 1);
    context.management.hidden = true;
    assert.equal(options.enabled(), false);
});

test("我的報名建議與列表共用本人紀錄篩選，保留可取消條件與分頁", async () => {
    const search = await keywordSearch();
    let options;
    const element = () => ({ hidden: false, value: "", checked: false, addEventListener() {},
        replaceChildren() {}, reset() {} });
    const nodes = {};
    for (const id of ["message", "registration-list", "action-message", "retry", "registration-search",
        "registration-pagination", "registration-previous", "registration-next", "clear-registration-search"]) {
        nodes[id] = element();
    }
    nodes["registration-search"].elements = { keyword: element(), cancelableOnly: element() };
    const context = vm.createContext({ document: { getElementById: id => nodes[id] },
        DndKeywordSearch: search, DndSearchSuggestions: { attach: value => { options = value; return {close() {}}; } },
        render() {}, renderPageJump() {}
    });
    const source = read("my-registrations.js");
    vm.runInContext(source.slice(0, source.indexOf('previousPage.addEventListener')), context);
    vm.runInContext(`registrations = [
        {eventTitle: "失落的礦坑 蕃茄", location: "台北", canCancel: true},
        {eventTitle: "失落的礦坑 蕃茄", location: "台中", canCancel: false},
        {eventTitle: "失落龍穴", location: "台北", canCancel: true}
    ];`, context);
    const result = await options.load({ keyword: "失落 礦坑 番茄", cancelableOnly: false });
    assert.equal(result.total, 2);
    assert.equal((await options.load({keyword: "失落 礦坑 番茄", cancelableOnly: true})).total, 1);
    nodes["registration-search"].elements.keyword.value = "失落 礦坑 番茄";
    options.onAll();
    assert.match(nodes.message.textContent, /共 2 筆/);
    // 只使用已載入的 registrations；這個測試環境未提供 fetch 或任何活動查詢 API。
    nodes["registration-search"].hidden = true;
    assert.equal(options.enabled(), false);
});
