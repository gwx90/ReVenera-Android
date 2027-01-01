// Evaluated after Android's init.js in a fresh context per source.
// There is no filesystem, network stack, UI bridge or persistent cookie jar here.
;((exchange) => {
    delete globalThis.__sourceExchange;
    const {parse, stringify} = JSON;
    const data = new Map();
    let key, source;
    const unavailable = Symbol();
    const denied = Symbol();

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
            case "load_setting": return source.settings?.[message.setting_key]?.default;
            case "save_data": data.set(message.data_key, message.data); return;
            case "delete_data": data.delete(message.data_key); return;
            case "load_data": return data.get(message.data_key) ?? null;
        }
    };

    function supportedVersion(version) {
        if (!version) return true;
        const [major, minor, patch, suffix] = version.split("+")[0].split(/[.-]/);
        const requested = [major, minor, patch].map(Number);
        const current = appVersion.split(".").map(Number);
        if (!requested.every(Number.isInteger)) return false;
        for (let i = 0; i < 3; i++) {
            if (requested[i] !== current[i]) return requested[i] < current[i];
        }
        return suffix !== "hotfix";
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
                search: typeof source.search?.load === "function",
                searchNext: typeof source.search?.loadNext === "function",
                ranking: typeof ranking?.load === "function",
                rankingNext: typeof ranking?.loadWithNext === "function",
                info: typeof source.comic?.loadInfo === "function",
                pages: typeof source.comic?.loadEp === "function",
                login: typeof source.account?.login === "function",
            }
        };
    }

    // The native API validates each allowed path and its arguments before
    // dispatch. Never hand the client raw VM handles or arbitrary callbacks.
    async function invoke(operation, args) {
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
            if (!/login expired/i.test(String(error)) || !Array.isArray(saved) ||
                saved.length !== 2 || typeof source.account?.login !== "function") throw error;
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
