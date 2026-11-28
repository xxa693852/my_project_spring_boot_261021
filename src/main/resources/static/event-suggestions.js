// 公開活動建議的資料來源；互動流程由 search-suggestions.js 統一處理。
(() => {
    const form = document.getElementById("event-search");
    DndSearchSuggestions.attach({
        form,
        input: form.elements.q,
        panel: document.getElementById("event-suggestions"),
        list: document.getElementById("event-suggestion-list"),
        status: document.getElementById("event-suggestion-status"),
        all: document.getElementById("event-suggestion-all"),
        parameters() {
            const params = new URLSearchParams();
            for (const name of ["q", "from", "through", "beginnerOnly", "availableOnly"]) {
                const control = form.elements.namedItem(name);
                if (control.type === "checkbox") {
                    if (control.checked) params.set(name, "true");
                } else if (control.value.trim()) {
                    params.set(name, control.value.trim());
                }
            }
            return params;
        },
        async load(params, signal) {
            const response = await fetch("/events/page?" + params, { signal });
            if (!response.ok) throw new Error("無法取得活動建議");
            const result = await response.json();
            return {
                total: result.totalEvents,
                items: result.events.map(event => ({
                    label: event.title + " · " + event.location,
                    title: event.title,
                    detail: event.location,
                    href: "/event-detail.html?" + new URLSearchParams({ id: event.id })
                }))
            };
        },
        allHref: params => "/events.html?" + params
    });
})();
