// Evaluated after Android's init.js in a fresh context per source.
// There is no filesystem, network stack, UI bridge or persistent cookie jar here.
;((exchange) => {
    delete globalThis.__sourceExchange;
    const {parse, stringify} = JSON;
    const data = new Map();
    let key, source;
    const unavailable = Symbol();
    const denied = Symbol();
    const browse = globalThis.__browseAdapter(() => source, denied, invoke);
    delete globalThis.__browseAdapter;

    globalThis.sendMessage = message => {
        switch (message.method) {
            case "getLocale": return "zh_CN";
            case "load_data":
            case "save_data":
            case "delete_data":
            case "load_setting":
            case "isLogged":
                if (message.key !== key) throw denied;
                break;
            case "http":
            case "cookie": {
                const raw = exchange(stringify(message));
                if (raw === null) throw unavailable;
                const response = parse(raw);
                if (message.method === "http" && message.bytes && Array.isArray(response.body)) {
                    response.body = new Uint8Array(response.body).buffer;
                }
                return response;
            }
            default: throw denied;
        }

        switch (message.method) {
            case "isLogged": return data.get("account") != null;
            case "load_setting": {
                const saved = data.get("settings");
                return saved && Object.hasOwn(saved, message.setting_key)
                    ? saved[message.setting_key] : source.settings?.[message.setting_key]?.default;
            }
            case "save_data": data.set(message.data_key, message.data); return;
            case "delete_data": data.delete(message.data_key); return;
            case "load_data": return data.get(message.data_key) ?? null;
        }
    };

    function supportedVersion(version) {
        return !version || exchange(stringify({method:"app_version", minimum:version})) === "true";
    }

    async function mount(expected, text, saved) {
        for (const [name, value] of Object.entries(saved ?? {})) data.set(name, value);
        // Same declared class convention as ComicSourceParser. Only the script
        // is code. In particular, no account, query, URL or ID is compiled.
        const match = /^\s*class\s+([A-Za-z_$][A-Za-z0-9_$]*)\s+extends\s+ComicSource\b/m.exec(text);
        if (!match) throw denied;
        key = expected;
        source = Function(text + "\nreturn new " + match[1] + "();")();
        if (source.key !== key || typeof source.name !== "string" || !source.name.trim() ||
            typeof source.version !== "string" || !source.version.trim() ||
            !supportedVersion(source.minAppVersion)) throw denied;
        ComicSource.sources[key] = source;
        if (typeof source.init === "function") await source.init();
        if (source.key !== key) throw denied;
        const ranking = source.categoryComics?.ranking;
        return {
            key, name: source.name, version: source.version,
            ranking: ranking?.options ?? [],
            url: source.url ?? "",
            cookies: typeof source.account?.loginWithCookies?.validate === "function"
                ? source.account.loginWithCookies.fields : [],
            website: typeof source.account?.loginWithWebview?.onLoginSuccess === "function"
                ? source.account.loginWithWebview.url : "",
            register: source.account?.registerWebsite ?? "",
            capabilities: {
                remote: (typeof source.favorites?.loadComics === "function" ||
                         typeof source.favorites?.loadNext === "function") &&
                         (!source.favorites.multiFolder || typeof source.favorites.loadFolders === "function"),
                search: typeof source.search?.load === "function",
                searchNext: typeof source.search?.loadNext === "function",
                category: typeof source.categoryComics?.load === "function",
                tagTarget: typeof source.comic?.onClickTag === "function",
                ranking: typeof ranking?.load === "function",
                rankingNext: typeof ranking?.loadWithNext === "function",
                info: typeof source.comic?.loadInfo === "function",
                thumbnails: typeof source.comic?.loadThumbnails === "function",
                comments: typeof source.comic?.loadComments === "function",
                archives: typeof source.comic?.archive?.getArchives === "function" &&
                          typeof source.comic?.archive?.getDownloadUrl === "function",
                pages: typeof source.comic?.loadEp === "function",
                login: typeof source.account?.login === "function",
            }
        };
    }

    // Use the same callbacks and argument order as Android RemoteFavorites.
    // An unsupported folder operation never falls back to local data.
    async function remote(operation, id, folder, enabled, page, cursor, favoriteId, name) {
        const f = source.favorites;
        if (!f) throw denied;
        const multi = f.multiFolder === true;
        const all = typeof f.allFavoritesId === 'string' ? f.allFavoritesId : null;
        const writable = typeof f.addOrDelFavorite === 'function';
        const call = (method, ...params) => invoke("favorites." + method, params);
        if (operation === "remoteFolders") {
            const folders = [];
            if (multi) {
                const raw = await call("loadFolders", id || null);
                const ids = raw.favorited ?? raw.favoritedFolders ?? raw.favoriteFolders ?? [];
                const members = new Set(Array.isArray(ids) ? ids.map(String) : []);
                const titles = new Map(all === null ? [] : [[all, '全部']]);
                for (const [key, value] of raw.folders instanceof Map ? raw.folders : Object.entries(raw.folders))
                    titles.set(String(key), String(value));
                for (const [key, title] of titles) folders.push({id:key, title, selected:members.has(key)});
            } else {
                const selected = id && typeof source.comic?.loadInfo === 'function'
                    ? (await invoke('comic.loadInfo', [id])).isFavorite === true : false;
                folders.push({id:'', title:'网络收藏', selected});
            }
            return {folders, multiple:multi, canModify:writable, allId:all,
                canCreate:multi && typeof f.addFolder === 'function',
                canDelete:multi && typeof f.deleteFolder === 'function'};
        }
        if (operation === "remoteList") {
            const numeric = typeof f.loadComics === 'function';
            const data = await call(numeric ? "loadComics" : "loadNext",
                numeric ? page : (cursor || null), multi ? folder : null);
            return {comics:data.comics, maxPage:data.maxPage, next:data.next, cursorPaged:!numeric, oldestFirst:f.isOldToNewSort === true};
        }
        let result;
        if (operation === "remoteCreate" && multi && name) result = await call("addFolder", name);
        else if (operation === "remoteDelete" && multi && folder !== all) result = await call("deleteFolder", folder);
        else if (operation === "remoteFavorite" && writable && id && typeof enabled === 'boolean')
            result = await call("addOrDelFavorite", id, multi ? folder : '', enabled, favoriteId || null);
        else throw denied;
        if (result === false) throw new Error();
        return {saved:enabled ?? true};
    }

    // Mirror SourceSettingSpecs. Only scalar values and option labels cross
    // the boundary. Validation and callbacks run inside the timed VM.
    function preferences() {
        const fields = [];
        for (const [key, spec] of Object.entries(source.settings ?? {})) {
            if (!spec || !key || key.length > 256 || fields.length >= 128) continue;
            const type = spec.type;
            const current = source.loadSetting(key);
            const field = { key, type, title: String(spec.title || key), value: "",
                buttonText: String(spec.buttonText || "执行"), options: [] };
            if (type === "select") {
                if (!Array.isArray(spec.options)) continue;
                field.options = spec.options.filter(o => o?.value != null).slice(0, 256)
                    .map(o => ({ value: String(o.value), text: String(o.text ?? o.value) }));
                if (!field.options.length) continue;
                field.value = String(current ?? field.options[0].value);
            } else if (type === "switch") field.value = String(current === true);
            else if (type === "input") field.value = String(current ?? "");
            else if (type !== "callback" || typeof spec.callback !== "function") continue;
            fields.push(field);
        }
        return fields;
    }

    async function changePreference(key, input) {
        const field = preferences().find(f => f.key === key);
        if (!field) return null;
        const spec = source.settings[key];
        let value = input;
        if (field.type === "callback") {
            await spec.callback();
            return preferences();
        }
        if (field.type === "switch") {
            if (input !== "true" && input !== "false") return null;
            value = input === "true";
        } else if (field.type === "select") {
            if (!field.options.some(o => o.value === input)) return null;
        } else if (field.type === "input" && spec.validator) {
            try { if (!new RegExp(spec.validator).test(input)) return null; }
            catch { return null; }
        }
        data.set("settings", { ...data.get("settings"), [key]: value });
        return preferences();
    }

    // The native API validates each allowed path and its arguments before
    // dispatch. Never hand the client raw VM handles or arbitrary callbacks.
    async function invoke(operation, args) {
        if (["#menu", "#feed", "#detail", "#media"].includes(operation)) return browse(operation, args);
        if (operation === "#remote") return remote(...args);
        if (operation === "#settings") return preferences();
        if (operation === "#setting") return changePreference(...args);
        if (operation === "#snapshot") return Object.fromEntries(data);
        if (operation === "#cookies") {
            const login = source.account?.loginWithCookies;
            if (typeof login?.validate !== "function") throw denied;
            if (await login.validate(args) !== true) return false;
            data.set("account", "ok");
            return true;
        }
        if (operation === "#web") {
            const login = source.account?.loginWithWebview;
            if (typeof login?.onLoginSuccess !== "function") throw denied;
            const [url, title, storage] = args;
            if (typeof login.checkStatus === "function" && !await login.checkStatus(url, title)) return false;
            data.set("_localStorage", storage);
            if (await login.onLoginSuccess() === false) return false;
            data.set("account", "ok");
            return true;
        }
        if (operation === "isLogged") return source.isLogged === true;
        if (operation === "account.logout") {
            try { await source.account?.logout?.(); }
            catch { /* Local logout also applies on remote failure. */ }
            finally { data.delete("account"); }
            return null;
        }
        let receiver = source;
        const fields = operation.split(".");
        const method = fields.pop();
        for (const field of fields) receiver = receiver?.[field];
        const fn = receiver?.[method];
        if (typeof fn !== "function") throw denied;
        if (operation === "account.login") {
            const result = await fn.apply(receiver, args);
            if (result !== false) data.set("account", args);
            return result !== false;
        }
        try {
            return await fn.apply(receiver, args);
        } catch (error) {
            const saved = data.get("account");
            const password = Array.isArray(saved) && saved.length === 2 &&
                saved.every(s => typeof s === "string") && typeof source.account?.login === "function";
            if (exchange(stringify({method:"relogin",operation,expired:/login expired/i.test(String(error)),password})) !== "true")
                throw error;
            // Android retries once, and only for a source that explicitly
            // reported an expired session and supports credential login.
            let ok;
            try { ok = await source.account.login(...saved); } catch { throw error; }
            if (ok === false) throw error;
            return await fn.apply(receiver, args);
        }
    }

    // Android's portable operations discard callbacks and binary objects.
    // Omit non-data fields and leave null in their array slots.
    function dataOnly(field, value) {
        if (typeof value === "function" || value instanceof ArrayBuffer ||
            ArrayBuffer.isView(value)) return undefined;
        if (value instanceof Map) return Object.fromEntries(value);
        if (value instanceof RegExp) return value.source;
        return value === undefined ? null : value;
    }

    return async encoded => {
        try {
            const request = parse(encoded);
            const result = source ? await invoke(request.operation, request.args)
                                  : await mount(request.key, request.script, request.saved);
            return stringify(result ?? null, dataOnly) ?? "null";
        } catch (error) {
            // The marker is outside JSON, so a source can still return an
            // object or string containing any of these names as normal data.
            if (error === unavailable) return "!offline";
            if (error === denied) return "!unsupported";
            if (/login (required|expired)/i.test(String(error))) return "!login_required";
            return "!source_error";
        }
    };
})(globalThis.__sourceExchange)
