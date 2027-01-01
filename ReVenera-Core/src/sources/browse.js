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

    // Carry the label and parameter together. An index into a random or
    // dynamically refreshed category list is not a stable page identity.
    async function categories(source) {
        const result = new Map();
        for (const part of list(source.category?.parts).slice(0, 64)) {
            if (!part) continue;
            const values = part.type === 'dynamic' && callable(part.loader)
                ? await part.loader() : part.categories;
            for (const [index, item] of list(values).entries()) {
                const label = typeof item === 'string' ? item : item?.label;
                if (!label) continue;
                const page = item.target?.page ?? part.itemType ?? 'category';
                const attr = item.target?.attributes ?? {};
                const param = attr.param ?? part.groupParam ?? part.categoryParams?.[index] ?? null;
                let id;
                if (page === 'category' && callable(source.categoryComics?.load)) {
                    id = JSON.stringify(['category', String(attr.category || label), param]);
                } else if (['search', 'search_with_namespace'].includes(page) &&
                    (callable(source.search?.load) || callable(source.search?.loadNext))) {
                    const text = page === 'search_with_namespace' ? part.name + ':' + label : attr.text || label;
                    id = JSON.stringify(['search', String(text), list(attr.options)]);
                }
                if (id && id.length <= 4096) result.set(id, String(label));
                if (result.size >= 1024) break;
            }
        }
        return [...result].map(([id, title]) => ({id, title}));
    }

    function categoryTarget(channel) {
        let target;
        try { target = JSON.parse(channel); } catch { throw denied; }
        if (!Array.isArray(target) || !['search', 'category'].includes(target[0]) ||
            typeof target[1] !== 'string') throw denied;
        return target;
    }

    async function menu(source, kind, channel) {
        const search = source.search, category = source.categoryComics;
        const discover = [];
        for (const [index, entry] of list(source.explore).entries()) {
            if (!entry || (!callable(entry.load) && !callable(entry.loadNext))) continue;
            if (blocks.has(entry.type) || ['multiPageComicList', 'mixed'].includes(entry.type)) {
                discover.push({id: String(index), title: String(entry.title || '发现')});
            }
        }
        const [target, name, param] = channel && kind !== 'discover'
            ? categoryTarget(channel) : [];
        const raw = target === 'category' && callable(category?.optionLoader)
            ? await category.optionLoader(name, param) : category?.optionList;
        const categoryFilters = target === 'search' ? filters(search?.optionList) : filters(raw, name);
        if (target === 'search') {
            for (const [i, option] of list(param).entries()) {
                if (categoryFilters[i]?.options.some(o => o.id === option)) categoryFilters[i].value = option;
            }
        }
        return {
            discover, categoryFilters, filters: filters(search?.optionList),
            categories: kind === 'menu' ? await categories(source) : [],
            suggest: callable(search?.suggest), tags: list(search?.tags).filter(t => typeof t === 'string').slice(0, 100),
            search: callable(search?.load) || callable(search?.loadNext),
            details: callable(source.comic?.loadInfo), read: callable(source.comic?.loadEp)
        };
    }

    async function load(source, kind, channel, keyword, options, page, cursor) {
        if (kind === 'category') {
            const [type, name, param] = categoryTarget(channel);
            if (type === 'category') return invoke('categoryComics.load', [name, param, options, page]);
            keyword = name;
            if (!options.length) options = list(param);
            kind = 'search';
        }
        if (kind === 'search') {
            if (!callable(source.search?.loadNext)) return invoke('search.load', [keyword, options, page]);
            return { ...await invoke('search.loadNext', [keyword, options, cursor]), cursorPaged: true };
        }
        if (kind === 'rank') {
            if (callable(source.categoryComics?.ranking?.load)) {
                return invoke('categoryComics.ranking.load', [channel, page]);
            }
            return { ...await invoke('categoryComics.ranking.loadWithNext', [channel, cursor]), cursorPaged: true };
        }
        if (kind !== 'discover' || !/^\d+$/.test(channel)) throw denied;
        const entry = list(source.explore)[channel];
        if (!entry) throw denied;
        if (blocks.has(entry.type)) {
            const parts = await entry.load();
            const comics = Array.isArray(parts) ? parts.flatMap(part => list(part?.comics)) :
                entries(parts).flatMap(([, values]) => list(values));
            return {comics, maxPage: 1};
        }
        if (entry.type === 'mixed') {
            const mixed = await entry.load(page);
            return { comics: list(mixed.data).flatMap(row => Array.isArray(row) ? row : list(row?.comics)),
                maxPage: mixed.maxPage };
        }
        if (entry.type !== 'multiPageComicList') throw denied;
        if (callable(entry.loadNext)) return { ...await entry.loadNext(cursor), cursorPaged: true };
        return entry.load(page);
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
