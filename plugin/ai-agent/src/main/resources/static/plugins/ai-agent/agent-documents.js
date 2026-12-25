// Extract text in the browser. Never resolve document URLs or execute formulas/macros.
const MAX = 65536;
const elements = (root, name) => Array.from(root.getElementsByTagNameNS('*', name));
const text = (root, tag) => elements(root, tag).map(e => e.textContent).join('');

async function office(file) {
    const { Unzip, UnzipInflate } = await import('./vendor/fflate-0.8.4.js');
    const parts = new Map();
    let budget = 12 * 1024 * 1024, entries = 0;
    const zip = new Unzip(entry => {
        if (++entries > 1500) throw Error();
        if (!/^(word\/document|xl\/(sharedStrings|workbook|worksheets\/sheet\d+))\.xml$/.test(entry.name)) return;
        if (entry.originalSize > budget || parts.has(entry.name)) throw Error();
        const pieces = [];
        entry.ondata = (err, chunk, done) => {
            if (err || (budget -= chunk.length) < 0) throw Error();
            pieces.push(chunk);
            if (done) parts.set(entry.name, new Blob(pieces));
        };
        entry.start();
    });
    zip.register(UnzipInflate);
    const bytes = new Uint8Array(await file.arrayBuffer());
    for (let i = 0; i < bytes.length; i += 4096) zip.push(bytes.subarray(i, i + 4096), i + 4096 >= bytes.length);
    async function xml(path) {
        const source = await parts.get(path).text();
        if (/<!DOCTYPE/i.test(source)) throw Error();
        const doc = new DOMParser().parseFromString(source, 'application/xml');
        if (doc.querySelector('parsererror')) throw Error();
        return doc;
    }
    if (/\.docx$/i.test(file.name)) {
        return elements(await xml('word/document.xml'), 'p').map(p => text(p, 't')).join('\n');
    }
    const strings = parts.has('xl/sharedStrings.xml')
        ? elements(await xml('xl/sharedStrings.xml'), 'si').map(s => text(s, 't')) : [];
    const sheets = elements(await xml('xl/workbook.xml'), 'sheet');
    const keys = [...parts.keys()].filter(k => k.startsWith('xl/worksheets/')).sort((a,b) => a.localeCompare(b, 'en', {numeric:true}));
    let result = '';
    for (const [i, key] of keys.entries()) {
        const sheet = await xml(key);
        result += '\n[' + (sheets[i]?.getAttribute('name') || key) + ']\n';
        for (const row of elements(sheet, 'row')) {
            for (const cell of elements(row, 'c')) {
                const type = cell.getAttribute('t'), raw = text(cell, 'v');
                const value = type === 's' ? strings[Number(raw)] : type === 'inlineStr' ? text(cell, 't') : raw;
                if (value) result += (cell.getAttribute('r') || '') + '=' + value + '\t';
                if (result.length > MAX) throw Error();
            }
            result += '\n';
        }
    }
    return result;
}

async function pdf(file) {
    const lib = await import('./vendor/pdf-6.5.438.js');
    lib.GlobalWorkerOptions.workerSrc = new URL('./vendor/pdf.worker-6.5.438.js', import.meta.url).href;
    const task = lib.getDocument({data: new Uint8Array(await file.arrayBuffer()), isEvalSupported:false,
        disableFontFace:true, useWasm:false, maxImageSize:20000000});
    let result = '';
    const timer = setTimeout(() => task.destroy(), 30000);
    try {
        const doc = await task.promise;
        if (doc.numPages > 150) throw Error();
        for (let page = 1; page <= doc.numPages; page++) {
            const sheet = await doc.getPage(page);
            const body = await sheet.getTextContent();
            for (const item of body.items) {
                if (item.str) result += item.str + (item.hasEOL ? '\n' : ' ');
                if (result.length > MAX) throw Error();
            }
            result += '\n';
            sheet.cleanup();
        }
        return result;
    } finally {
        clearTimeout(timer);
        await task.destroy();
    }
}

export async function extract(file) {
    const value = await (/\.pdf$/i.test(file.name) ? pdf(file) : office(file));
    const clean = value.replace(/[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]/g, '').trim();
    const blob = new Blob([clean], {type:'text/plain'});
    if (!blob.size || blob.size > MAX) throw Error();
    return blob;
}
