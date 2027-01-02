// Host-only adapters. Keep callbacks in the source VM and preserve the order
// of chapter dictionaries before a JSON object can be sorted by another host.
globalThis.__browseAdapter = (getSource, denied, invoke) => {
    const list = items => Array.isArray(items) ? items : [];
    const entries = obj => obj instanceof Map ? [...obj] : Object.entries(obj ?? {});
    const callable = fn => typeof fn === 'function';
    const blocks = new Set(['multiPartPage', 'singlePageWithMultiPart']);

    function filters(raw, category) {
        const result = [];
        for (const group of list(raw).slice(0, 32)) {
            if (!group || list(group.notShowWhen).includes(category) ||
                (list(group.showWhen).length && !group.showWhen.includes(category))) continue;
            const options = new Map();
            for (const option of list(group.options).slice(0, 256)) {
                if (typeof option !== 'string') continue;
                const i = option.indexOf('-');
                if (i > 0) options.set(option.slice(0, i), option.slice(i + 1));
            }
            if (!options.size) continue;
            const value = String(group.default ?? '').replace(/^"|"$/g, '');
            result.push({
                title: String(group.label || '筛选'),
                options: [...options].map(([id, title]) => ({id, title})),
                value: options.has(value) ? value : options.keys().next().value
            });
        }
        return result;
    }

    // Only legacy bare strings need a target synthesized here. The Rust
    // decoder handles scripted actions, old jump strings and modern maps.
    async function categories(source) {
        const result = [];
        for (const part of list(source.category?.parts).slice(0, 64)) {
            if (!part) continue;
            const values = part.type === 'dynamic' && callable(part.loader)
                ? await part.loader() : part.categories;
            for (const [index, item] of list(values).entries()) {
                const label = typeof item === 'string' ? item : item?.label;
                if (!label) continue;
                let target = item.target;
                if (typeof item === 'string') {
                    const page = part.itemType ?? 'category';
                    target = page === 'search_with_namespace'
                        ? {page: 'search', keyword: part.name + ':' + label}
                        : {page, keyword: label, param: part.groupParam ?? part.categoryParams?.[index] ?? null};
                }
                result.push({title:String(label), target});
                if (result.length === 1024) return result;
            }
        }
        return result;
    }

    async function menu(source, kind, target, name, param) {
        const search = source.search, category = source.categoryComics;
        const discover = [];
        for (const [index, entry] of list(source.explore).entries()) {
            if (!entry) continue;
            const cursorPaged = entry.type === 'multiPageComicList' && callable(entry.loadNext);
            if (!cursorPaged && !callable(entry.load)) continue;
            if (blocks.has(entry.type) || ['multiPageComicList', 'mixed'].includes(entry.type)) {
                discover.push({id: String(index), title: String(entry.title || '发现'), cursorPaged});
            }
        }
        const raw = target === 'category' && callable(category?.optionLoader)
            ? await category.optionLoader(name, param) : category?.optionList;
        const categoryFilters = target === 'search' ? filters(search?.optionList) : filters(raw, name);
        return {
            discover, categoryFilters, filters: filters(search?.optionList),
            categories: kind === 'menu' ? await categories(source) : [],
            suggest: callable(search?.suggest), tags: list(search?.tags).filter(t => typeof t === 'string').slice(0, 100),
            search: callable(search?.load) || callable(search?.loadNext),
            details: callable(source.comic?.loadInfo), read: callable(source.comic?.loadEp)
        };
    }

    // The selected method, arguments and paging mode come from Rust.
    // Retain JS insertion order when flattening sections and mixed pages.
    async function load(source, channel, operation, position) {
        const entry = list(source.explore)[channel];
        if (!entry) throw denied;
        if (blocks.has(entry.type)) {
            const parts = await invoke(operation, []);
            const comics = Array.isArray(parts) ? parts.flatMap(part => list(part?.comics)) :
                entries(parts).flatMap(([, values]) => list(values));
            return {comics, maxPage: 1};
        }
        const result = await invoke(operation, [position]);
        if (entry.type === 'mixed') {
            return {comics: list(result.data).flatMap(row => Array.isArray(row) ? row : list(row?.comics)),
                maxPage: result.maxPage};
        }
        return result;
    }

    async function detail(source, id) {
        const info = await invoke('comic.loadInfo', [id]);
        if (!info || typeof info !== 'object') throw new Error();
        const chapters = [];
        if (callable(source.comic?.loadEp)) {
            for (const [label, value] of entries(info.chapters)) {
                if (value && typeof value === 'object') {
                    for (const [key, title] of entries(value)) {
                        chapters.push({id: String(key), group: String(label), title: String(title || key)});
                    }
                } else chapters.push({id: String(label), group: '', title: String(value || label)});
            }
            if (!chapters.length && info.chapters == null) {
                chapters.push({id: '', group: '', title: '开始阅读'});
            }
        }
        return {...info, chapters};
    }

    return async (operation, args) => {
        const source = getSource();
        switch (operation) {
            case '#menu': return menu(source, ...args);
            case '#feed': return load(source, ...args);
            case '#detail': return detail(source, ...args);
            case '#media': {
                const [url, id, chapter, thumbnail] = args;
                const config = thumbnail ? await source.comic?.onThumbnailLoad?.(url) :
                    await source.comic?.onImageLoad?.(url, id, chapter || null);
                if (config?.modifyImage || config?.onResponse || (config?.method && config.method !== 'GET')) throw denied;
                return {url: config?.url || url, headers: config?.headers || {}};
            }
            default: throw denied;
        }
    };
};
