// This context receives dimensions and source-provided code only. The source
// object, user data, transport, pixels and native handles never enter it.
delete globalThis.__sourceExchange;
(async encoded => {
    const [script, width, height] = JSON.parse(encoded).args;
    const commands = [];
    let next = 0;
    const record = operation => {
        if (commands.length >= 8192) throw new Error();
        commands.push(operation);
    };
    const n = Math.trunc;
    class Image {
        constructor(width, height) {
            this.key = next++;
            this.width = width;
            this.height = height;
        }
        static empty(w, h) {
            record({empty: [n(w), n(h)]});
            return new Image(n(w), n(h));
        }
        copyRange(x, y, w, h) {
            record({copy: [this.key, n(x), n(y), n(w), n(h)]});
            return new Image(n(w), n(h));
        }
        copyAndRotate90() {
            record({rotate: this.key});
            return new Image(this.height, this.width);
        }
        fillImageAt(x, y, source) {
            this.fillImageRangeAt(x, y, source, 0, 0, source.width, source.height);
        }
        fillImageRangeAt(x, y, source, sx, sy, w, h) {
            record({fill: [this.key, n(x), n(y), source.key, n(sx), n(sy), n(w), n(h)]});
        }
    }
    const modify = Function('Image', script + '\nreturn modifyImage;')(Image);
    const result = await modify(new Image(width, height));
    return JSON.stringify({commands, output: result.key});
})
