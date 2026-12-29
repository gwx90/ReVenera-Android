// Evaluated before the unmodified Venera library. Only sendMessage and the
// script argument decoder are public. Native callback handles belong to this VM.
((sync, start, retain, release, settle) => {
    const pending = new Map();
    let sequence = 0;

    // Handles remain ours until JNI accepts the entire encoded value.
    function sendEncoded(value, deliver) {
        const seen = new Set();
        const handles = [];
        function encode(item, receiver) {
            if (item == null) return null;
            if (item instanceof ArrayBuffer) item = new Uint8Array(item);
            if (ArrayBuffer.isView(item)) {
                const view = new Uint8Array(item.buffer, item.byteOffset, item.byteLength);
                return {__reveneraBytes: view.toBase64()};
            }
            if (typeof item === 'function') {
                const id = retain(receiver ? item.bind(receiver) : item);
                handles.push(id);
                return {__reveneraCallback: id};
            }
            if (item instanceof RegExp) return item.source;
            if (typeof item !== 'object') return item;
            if (seen.has(item)) return null;
            seen.add(item);
            const fields = item instanceof Map ? Object.fromEntries(item) : item;
            const result = Array.isArray(item) ? [] : Object.create(null);
            // JSON drops named array properties. Never retain callbacks for those.
            if (Array.isArray(item)) {
                for (let i = 0; i < item.length; ++i) result[i] = encode(item[i], item);
            } else {
                for (const key of Object.keys(fields)) result[key] = encode(fields[key], item);
            }
            seen.delete(item);
            // A source can store literal JSON with the same names as wire tags.
            if (!Array.isArray(result) && Object.keys(result).some(k => k.startsWith('__revenera')))
                return {__reveneraObject: result};
            return result;
        }
        let accepted = false;
        try {
            const response = deliver(JSON.stringify(encode(value)));
            accepted = response !== false;
            return response;
        } finally {
            if (!accepted) handles.forEach(release);
        }
    }

    function decode(value) {
        if (!value || typeof value !== 'object') return value;
        if (typeof value.__reveneraBytes === 'string' && Object.keys(value).length === 1)
            return Uint8Array.fromBase64(value.__reveneraBytes).buffer;
        if (Object.hasOwn(value, '__reveneraObject') && Object.keys(value).length === 1)
            value = value.__reveneraObject;
        for (const key of Object.keys(value)) value[key] = decode(value[key]);
        return value;
    }

    function sendMessage(message) {
        if (!message || typeof message !== 'object' || Array.isArray(message))
            throw new TypeError('脚本桥接消息无效');
        const {method, function: operation} = message;
        if (method === 'compute' && typeof message.function !== 'string')
            throw new TypeError('函数必须是字符串');
        const async = ['http', 'delay', 'compute', 'setClipboard', 'getClipboard'].includes(method)
            || (method === 'UI' && !['showLoading', 'cancelLoading'].includes(operation));
        if (!async) {
            const result = JSON.parse(sendEncoded(message, sync));
            if (result && result.__reveneraBridgeError != null) throw result.__reveneraBridgeError;
            return decode(result);
        }
        return new Promise((resolve, reject) => {
            const token = ++sequence;
            pending.set(token, {resolve, reject, http: method === 'http'});
            try {
                if (!sendEncoded(message, encoded => start(token, encoded))) complete(token, null, null);
            } catch (e) {
                pending.delete(token);
                reject(e);
            }
        });
    }

    function finish(token, result) {
        const failure = e => settle(token, e, true);
        function success(value) {
            try {
                sendEncoded(value, encoded => settle(token, encoded, false));
            } catch (e) {
                failure(e);
            }
        }
        if (result instanceof Promise) result.then(success, failure);
        else success(result);
    }

    function complete(token, encoded, error) {
        const waiter = pending.get(token);
        if (!waiter) return;
        pending.delete(token);
        // Sources share in-flight HTTP promises across calls and clear them in finally.
        // Keep cancelled timers and UI callbacks dormant.
        if (encoded == null && error == null) {
            if (waiter.http) waiter.reject(new Error('网络请求已取消'));
            return;
        }
        if (error != null) return waiter.reject(error);
        try {
            waiter.resolve(decode(JSON.parse(encoded)));
        } catch (e) {
            waiter.reject(e);
        }
    }

    // The pool serializes pages. Never send page data or onCancel through the JSON codec.
    let page;
    async function process(run, input, limit) {
        const state = page = {};
        const result = await run(input);
        if (page !== state) return;
        let bytes = result;
        if (result && typeof result === 'object' && 'image' in result) {
            if (typeof result.onCancel === 'function') state.cancel = result.onCancel.bind(result);
            bytes = await result.image;
            if (page !== state) return;
        }
        if (bytes instanceof ArrayBuffer) bytes = new Uint8Array(bytes);
        if (!ArrayBuffer.isView(bytes) || !bytes.byteLength || bytes.byteLength > limit)
            throw new RangeError('图片处理脚本返回的图片大小或类型无效');
        state.bytes = new Uint8Array(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    }

    function finishImage(cancel) {
        const state = page;
        page = null;
        if (cancel) state?.cancel?.();
        else return state?.bytes;
    }

    globalThis.sendMessage = sendMessage;
    globalThis.__revenera_decode = decode;
    return [finish, complete, (fn, encoded) => fn(...decode(JSON.parse(encoded))), process, finishImage];
})
