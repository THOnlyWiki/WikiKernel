/*
 * 「特殊:AI代理」交互：
 *  - #ai-agent-send：把输入框内容发给 POST /api/ai-agent/stream（可带 AI 厂商及附件），渲染回复（Markdown）/ 步骤 / 待确认提案；
 *  - **多条目提案**：#ai-agent-proposal-list 列出本次会话的全部待确认提案（正文 + 它引用的模板等），
 *    可点条目切换审阅、「确认提交这个」逐个提交，或点「全部确认提交」一键提交（POST /api/ai-agent/apply-all）；
 *  - 刷新还原：GET /api/ai-agent/session 取回对话记录、步骤轨迹与全部待确认提案；
 *  - 提案面板：预览（服务端渲染）/ 差异 / Wikitext（**可直接改**）三个页签；
 *  - 所有动态文案由模板注入到 #ai-agent-root 的 data-msg-* 属性（随界面语言切换）。
 */
(function () {
    'use strict';

    var MESSAGES = window.WIKI_MESSAGES || {};
    var root = document.getElementById('ai-agent-root');
    if (!root) {
        return;
    }

    var msg = function (name) { return root.getAttribute('data-msg-' + name) || ''; };
    var messages = document.getElementById('ai-agent-messages');
    var status = document.getElementById('ai-agent-status');
    var input = document.getElementById('ai-agent-input');
    var providerSelect = document.getElementById('ai-agent-provider');
    var sendButton = document.getElementById('ai-agent-send');
    var imageFile = document.getElementById('ai-image-file');
    var imageButton = document.getElementById('ai-image');
    var attachments = [];
    var attachmentVersion = 0;
    var loadingFiles = false;
    var activeTurn = '';
    var tray = document.getElementById('ai-attachments');
    var fileList = document.getElementById('ai-file-list');

    var visionSelect = document.getElementById('ai-vision');
    var dialog = document.getElementById('ai-file-dialog');
    var form = document.getElementById('ai-publish-form');
    var publish = document.getElementById('ai-publish');
    var reuse = document.getElementById('ai-reuse-file');
    var fileResult = document.getElementById('ai-file-result');
    var reviewingFile, uploadBusy = false;
    var attachmentCache = new Map();
    var cachePrefix = 'wk-files:' + root.dataset.viewerId + ':';

    // Keep originals in this browser tab, separate from server chat snapshots.
    function rememberFiles(id, batch, items) {
        if (!items.length) return;
        var key = cachePrefix + id + ':' + batch;
        attachmentCache.set(key,items);
        while (attachmentCache.size > 8) attachmentCache.delete(attachmentCache.keys().next().value);
        try {
            for (var k of Object.keys(sessionStorage).filter(k => k.startsWith('wk-files:'))) {
                if (!k.startsWith(cachePrefix) || Number(sessionStorage.getItem(k).split('|',1)[0]) < Date.now()) sessionStorage.removeItem(k);
            }
            if (items.reduce((n,f) => n + f.original.size,0) > 3*1024*1024) return;
            Promise.all(items.map(async f=>({name:f.name,type:f.original.type,raw:f.document ? await base64(f.original) : f.data})))
                .then(files=>{if(attachmentCache.has(key)) sessionStorage.setItem(key,(Date.now()+7200000)+'|'+JSON.stringify(files));})
                .catch(()=>{});
        } catch (_) { /* Storage is optional. */ }
    }
    function forgetFiles(id) {
        var prefix = cachePrefix + id + ':';
        for (var k of attachmentCache.keys()) if (k.startsWith(prefix)) attachmentCache.delete(k);
        try { Object.keys(sessionStorage).filter(k=>k.startsWith(prefix)).forEach(k=>sessionStorage.removeItem(k)); }
        catch (_) {}
    }
    function previousFiles(id,batch) {
        var key = cachePrefix + id + ':' + batch;
        if (attachmentCache.has(key)) return attachmentCache.get(key);
        try {
            var value = sessionStorage.getItem(key);
            if (!value || Number(value.split('|',1)[0]) < Date.now()) return [];
            return JSON.parse(value.slice(value.indexOf('|')+1)).map(f=>{
                var original = new File([Uint8Array.from(atob(f.raw), c=>c.charCodeAt(0))],f.name,{type:f.type});
                return {original,name:f.name,mediaType:/^image\/(png|jpeg)$/.test(f.type)?f.type:'',data:f.raw};
            });
        } catch (_) { return []; }
    }
    function base64(blob) {
        return new Promise((resolve,reject)=>{
            var reader = new FileReader();
            reader.onload = ()=>resolve(reader.result.split(',')[1]);
            reader.onerror = reader.onabort = reject;
            reader.readAsDataURL(blob);
        });
    }

    function fillVision() {
        var active = attachments.some(f=>f.mediaType);
        byId('ai-vision-row').hidden = !active || isDemoProvider();
        if (!active) return;
        var old = visionSelect.value;
        var known = catalogs.get(providerSelect.value)?.vision?.[modelName()];
        visionSelect.replaceChildren(new Option(msg('direct')+(known===false?' · '+msg('textonly'):known?' · '+msg('reported'):''),''));
        for (var opt of providerSelect.options) {
            if (demoProviders.includes(opt.value)) continue;
            var catalog = catalogs.get(opt.value);
            for (var name of new Set([opt.dataset.model,...(catalog?.models || [])])) {
                if (!name || (opt.value===providerSelect.value && name===modelName()) || /embedding|reranker/i.test(name)) continue;
                var support = catalog?.vision?.[name];
                if (support === false) continue;
                var option = new Option(opt.dataset.label+' · '+name+' · '+msg(support?'reported':'unknown'),JSON.stringify([opt.value,name]));
                visionSelect.add(option);
                if (option.value===old) option.selected = true;
            }
        }
    }

    function fileChip(file,sent,suggestion) {
        var chip = document.createElement('button');
        chip.type = 'button';
        chip.className = 'ai-file-chip';
        chip.title = file.name;
        if (file.mediaType) {
            var img = document.createElement('img');
            img.alt = '';
            img.src = 'data:'+file.mediaType+';base64,'+file.data;
            chip.append(img);
        }
        var label = document.createElement('span');
        label.textContent = (suggestion ? msg('publish')+' · ' : '')+(suggestion?.name || file.name);
        chip.append(label);
        chip.onclick = ()=>{ if (!busy && !loadingFiles) openFile(file,sent,suggestion); };
        return chip;
    }
    function sentFiles(body,items,suggestions) {
        if (!items.length) return;
        var list = document.createElement('div');
        list.className = 'ai-sent-files';
        items.forEach((file,i)=>list.append(fileChip(file,true,suggestions?.find(s=>s.index===i+1))));
        body.append(list);
    }
    function renderFiles() {
        fileList.replaceChildren();
        tray.hidden = !loadingFiles && !attachments.length;
        imageButton.classList.toggle('selected', !!attachments.length);
        attachments.forEach(file=>{
            var group = document.createElement('div');
            group.className = 'ai-file-group';
            var remove = document.createElement('button');
            remove.type = 'button';
            remove.textContent = '×';
            remove.setAttribute('aria-label',msg('delete')+' '+file.name);
            remove.onclick = ()=>{
                if (busy || loadingFiles) return;
                attachments = attachments.filter(item=>item!==file);
                renderFiles();
            };
            group.append(fileChip(file,false),remove);
            fileList.append(group);
        });
        if (loadingFiles) fileList.append(msg('loading-files'));
        fillVision();
    }

    function clearFiles() {
        attachmentVersion++;
        loadingFiles = false;
        attachments = [];
        renderFiles();
    }

    async function attach(files) {
        if (busy || loadingFiles || !files.length) return;
        var version = ++attachmentVersion;
        loadingFiles = true;
        renderFiles();
        try {
            var total = attachments.reduce((n, file) => n + (file.mediaType ? 0 : file.size), 0);
            if (files.length + attachments.length > 8) throw new Error();
            var items = [];
            for (var file of files) {
                var image = ['image/png','image/jpeg'].includes(file.type);
                var doc = /\.(pdf|docx|xlsx)$/i.test(file.name);
                if (!file.size || file.size > (image?2097152:doc?8388608:65536)
                    || (!image && !doc && !/\.(txt|md|markdown|wiki|wikitext|csv|tsv|json|yaml|yml|log|xml|html|css|js|ts|java|py|lua)$/i.test(file.name))) throw Error();
                var blob = file;
                if (doc) {
                    try { blob = await (await import('./agent-documents.js?v=1.9.0')).extract(file); }
                    catch (_) { throw Error('invaliddocument'); }
                }
                if (!image && (total += blob.size) > 65536) throw Error();
                var data = await base64(blob);
                if (attachments.concat(items).some(f=>f.name===file.name && f.data===data)) throw Error('duplicate');
                items.push({original:file,name:file.name,document:doc,size:blob.size,mediaType:image?file.type:'',data});
            }
            if (version !== attachmentVersion) return;
            attachments.push(...items);
            if (items.some(f=>f.mediaType) && personal()) loadModels(false);
            clearStatus();
        } catch (err) {
            if (version === attachmentVersion) showStatus(msg(['duplicate','invaliddocument'].includes(err.message)?err.message:'invalid-files'), false);
        } finally {
            if (version === attachmentVersion) {
                loadingFiles = false;
                renderFiles();
            }
        }
    }
    function openFile(file, sent, suggestion) {
        reviewingFile = file;
        var preview = byId('ai-file-preview'), excerpt = byId('ai-file-text');
        byId('ai-file-heading').textContent = file.name;
        preview.hidden = !file.mediaType;
        if (file.mediaType) preview.src = 'data:'+file.mediaType+';base64,'+file.data;
        else preview.removeAttribute('src');
        excerpt.hidden = !!file.mediaType;
        excerpt.textContent = '';
        if (!file.mediaType) {
            if (/\.(pdf|docx|xlsx)$/i.test(file.name) && !file.document) {
                excerpt.textContent = msg('loading-files');
                import('./agent-documents.js?v=1.9.0').then(mod=>mod.extract(file.original)).then(blob=>blob.text())
                    .then(text=>{if (reviewingFile===file) excerpt.textContent=text;})
                    .catch(()=>{if (reviewingFile===file) excerpt.textContent=msg('invaliddocument');});
            } else excerpt.textContent = new TextDecoder().decode(Uint8Array.from(atob(file.data),c=>c.charCodeAt(0)));
        }
        form.reset();
        form.elements.filename.value = suggestion?.name || file.name;
        for (var key of ['description','source','page']) form.elements[key].value = suggestion?.[key] || '';
        form.hidden = !suggestion;
        publish.hidden = !!suggestion;
        reuse.hidden = !sent;
        fileResult.replaceChildren();
        dialog.showModal();
    }
    byId('ai-file-close').onclick = ()=>{if (!uploadBusy) dialog.close();};
    dialog.oncancel = e=>{if (uploadBusy) e.preventDefault();};
    reuse.onclick = ()=>{dialog.close();attach([reviewingFile.original]);};
    publish.onclick = ()=>{form.hidden=false;publish.hidden=true;form.elements.filename.focus();};

    function linkText(element, text, url) {
        element.textContent = text;
        if (!url || !url.startsWith('/') || new URL(url,location.href).origin !== location.origin) return;
        var a = document.createElement('a');
        a.href = url;
        a.textContent = text;
        a.target = '_blank';
        a.rel = 'noopener';
        element.replaceChildren(a);
    }
    form.onsubmit = async function(event) {
        event.preventDefault();
        if (uploadBusy || busy || !canLeave()) return;
        var original = reviewingFile.original;
        var name = form.elements.filename.value.trim();
        var ext = original.name.match(/\.[a-z0-9]+$/i)?.[0];
        if (!ext || !name.toLowerCase().endsWith(ext.toLowerCase()) || /[\\/:*?"<>|{}\[\]]/.test(name)) {
            fileResult.textContent = msg('filename')+' · '+original.name; return;
        }
        var description = form.elements.description.value.trim();
        var source = form.elements.source.value.trim();
        var page = form.elements.page.value.trim();
        var body = new FormData();
        body.append('file',original);
        body.append('name',name);
        body.append('description',[description,source && msg('source')+' · '+source].filter(Boolean).join('\n'));
        body.append('license',form.elements.license.value);
        body.append('createOnly','true');
        uploadBusy = true;
        form.inert = reuse.disabled = true;
        fileResult.textContent = msg('uploading');
        try {
            var result = await fetch('/api/files/upload',{method:'POST',headers:{'X-Requested-With':'XMLHttpRequest'},body}).then(r=>r.json());
            if (result.code !== 200 || !result.data) { fileResult.textContent = result.message || msg('uploaderror'); return; }
            form.hidden = true;
            var info = result.data;
            if (info.pending || !info.name || !info.pageUrl) {
                fileResult.textContent = result.message || msg('pending'); return;
            }
            var label = msg('published')+' · '+info.name;
            linkText(fileResult,label,info.pageUrl);
            linkText(addMessage('system',label),label,info.pageUrl);
            if (page) {
                var inserted = await post('/api/ai-agent/insert-file',{session,name:info.name,page});
                if (inserted.code !== 200) { fileResult.append(' · '+inserted.message);return; }
                session = inserted.data.session;
                addMessage('system',inserted.data.message);
                renderProposals(inserted.data.proposals, inserted.data.id);
                loadHistory();
                dialog.close();
            }
        } catch (_) { fileResult.append(' · '+(MESSAGES.networkError || msg('failed'))); }
        finally { uploadBusy = false; form.inert = reuse.disabled = false; }
    };

    imageButton.onclick = function () { if (!busy && !loadingFiles) imageFile.click(); };
    imageFile.onchange = function () {
        var files = Array.from(imageFile.files);
        imageFile.value = '';
        return attach(files);
    };
    input.addEventListener('paste', function (event) {
        if (!event.clipboardData?.files.length) return;
        event.preventDefault();
        attach(Array.from(event.clipboardData.files));
    });
    ['dragover', 'drop'].forEach(function (type) {
        root.addEventListener(type, function (event) {
            if (!event.dataTransfer?.types.includes('Files')) return;
            event.preventDefault();
            if (type === 'drop') attach(Array.from(event.dataTransfer.files));
        });
    });
    var listBox = document.getElementById('ai-agent-proposal-list');
    var listItems = document.getElementById('ai-agent-proposal-items');
    var listCount = document.getElementById('ai-agent-proposal-count');
    var applyAllButton = document.getElementById('ai-agent-apply-all');
    var panel = document.getElementById('ai-agent-proposal');
    var panelTitle = document.getElementById('ai-agent-proposal-title');
    var panelMeta = document.getElementById('ai-agent-proposal-meta');
    var conflictBox = document.getElementById('ai-agent-conflict');
    var commentInput = document.getElementById('ai-agent-comment');
    var sourceInput = document.getElementById('ai-agent-source');
    var sourceStatus = document.getElementById('ai-agent-source-status');
    var refreshPreviewButton = document.getElementById('ai-agent-refresh-preview');
    var applyButton = document.getElementById('ai-agent-apply');
    var regenerateButton = document.getElementById('ai-agent-regenerate');
    var discardButton = document.getElementById('ai-agent-discard');
    var demoNotice = document.getElementById('ai-agent-demo-notice');

    /** 演示厂商 id（模板从厂商目录注入到 data-demo-providers；不在脚本里写死）。 */
    var demoProviders = String(root.getAttribute('data-demo-providers') || '')
        .split(',')
        .map(function (value) { return value.trim(); })
        .filter(function (value) { return value !== ''; });

    var session = '';
    var proposals = [];
    var currentProposal = null;
    var busy = false;
    // 非演示厂商下的原始 placeholder（切回真实厂商时要还原）
    var defaultPlaceholder = input ? (input.getAttribute('placeholder') || '') : '';

    var welcome = document.getElementById('ai-welcome');
    var historyList = document.getElementById('ai-sessions');
    var search = document.getElementById('ai-search');
    var review = document.getElementById('ai-review');
    var toggle = document.getElementById('ai-review-toggle');
    var tool = document.getElementById('ai-tool');
    var term = document.getElementById('ai-term');
    var sharing = document.getElementById('ai-sharing');
    var historyRows = [];
    var mcpSharing = sharing.textContent;
    var webButtons = root.querySelectorAll('[data-web-tool]');
    function updateTools() {
        if (!tool) return;
        webButtons.forEach(function (button) { button.hidden = isDemoProvider(); });
        tool.parentElement.hidden = isDemoProvider() || (!tool.value && tool.parentElement.dataset.mcp !== 'true');
    }
    webButtons.forEach(function (button) {
        button.onclick = function () { tool.value = button.dataset.webTool; selectTool(); };
    });

    function selectTool() {
        if (!tool) return;
        var web = tool.value === '@websearch' || tool.value === '@webread';
        term.maxLength = web ? (tool.value === '@webread' ? 2048 : 240) : 120;
        term.placeholder = web ? (tool.value === '@webread' ? 'https://…' : tool.parentElement.dataset.search) : msg('term');
        term.setAttribute('aria-label', term.placeholder);
        sharing.textContent = web ? tool.parentElement.dataset.web : mcpSharing;
        updateTools();
        term.hidden = sharing.hidden = !tool.value;
        term.value = '';
        root.classList.remove('has-tool-input');
        if (tool.value) {
            sharing.before(tool.parentElement);
            popup();
            term.focus();
        } else {
            byId('ai-options').appendChild(tool.parentElement);
        }
    }
    if (tool) tool.addEventListener('change', selectTool);
    if (term) term.addEventListener('input', function () {
        root.classList.toggle('has-tool-input', !!term.value.trim());
    });
    if (term) term.addEventListener('keydown', function (event) {
        if (event.key === 'Enter' && !event.isComposing) {
            event.preventDefault();
            chat(input.value.trim());
        }
    });

    function dirty() {
        return currentProposal && (currentProposal.content !== sourceInput.value ||
            (currentProposal.comment || '') !== commentInput.value);
    }

    function canLeave() {
        return !busy && (!dirty() || window.confirm(msg('dirty')));
    }

    function showReview(open) {
        if (open) root.classList.remove('nav-open');
        review.inert = !open;
        review.hidden = !open;
        root.classList.toggle('reviewing', open);
        toggle.setAttribute('aria-expanded', String(open));
    }

    function reset() {
        if (speech) speech.abort();
        popup();
        session = '';
        messages.replaceChildren();
        welcome.hidden = false;
        input.value = '';
        input.style.height = '';
        clearFiles();
        if (tool) { tool.value = ''; selectTool(); }
        renderProposals([], '');
        clearStatus();
        renderHistory();
        root.classList.remove('nav-open');
    }

    function renderHistory() {
        historyList.replaceChildren();
        var drafts = document.getElementById('ai-pending');
        drafts.replaceChildren();
        historyRows.forEach(function (row) {
            if (!row.title.toLowerCase().includes(search.value.trim().toLowerCase())) return;
            var line = document.createElement('div');
            line.classList.toggle('active', row.id === session);
            var open = document.createElement('button');
            open.type = 'button';
            open.textContent = (row.pending ? '• ' : '') + row.title;
            open.title = row.title;
            open.onclick = function () { if (canLeave()) restore(row.id); };
            var remove = document.createElement('button');
            remove.type = 'button';
            remove.textContent = '×';
            remove.title = msg('delete');
            remove.setAttribute('aria-label', msg('delete') + ' ' + row.title);
            remove.onclick = async function () {
                if (busy || !window.confirm(msg('confirm-delete'))) return;
                setBusy(true);
                try {
                    var result = await post('/api/ai-agent/delete-session', { session: row.id });
                    if (result.code !== 200) return showStatus(result.message, false);
                    forgetFiles(row.id);
                    if (session === row.id) reset();
                    await loadHistory();
                } catch (_) { showStatus(msg('failed'), false); }
                finally { setBusy(false); }
            };
            line.append(open, remove);
            if (row.pending) {
                var draft = open.cloneNode(true);
                draft.onclick = open.onclick;
                drafts.appendChild(draft);
            }
            historyList.appendChild(line);
        });
        if (!drafts.children.length) drafts.textContent = msg('no-drafts');
    }

    async function loadHistory() {
        try {
            var result = await fetch('/api/ai-agent/sessions', { cache: 'no-store' }).then(r => r.json());
            if (result.code === 200) {
                historyRows = result.data.sessions;
                renderHistory();
            }
        } catch (_) { showStatus(msg('failed'), false); }
    }

    search.addEventListener('input', renderHistory);
    document.getElementById('ai-new').onclick = function () {
        if (canLeave()) { reset(); input.focus(); }
    };
    document.getElementById('ai-menu').onclick = function () {
        if (root.clientWidth >= 800 && root.clientWidth <= 1120 && !review.hidden) {
            showReview(false);
            root.classList.remove('nav-closed');
            return;
        }
        root.classList.toggle(root.clientWidth < 800 ? 'nav-open' : 'nav-closed');
    };
    function byId(id) { return document.getElementById(id); }
    // The skin may change the content column without resizing the viewport.
    var left = byId('ai-split-history'), right = byId('ai-split-review');
    var sizes = {};
    try { sizes = JSON.parse(localStorage.getItem('wiki.ai.widths') || '{}') || {}; } catch (_) {}
    function layoutColumns() {
        var width = root.clientWidth;
        if (width < 800) return;
        var historyVisible = left.offsetWidth > 0;
        var reviewing = right.offsetWidth > 0;
        var space = width - left.offsetWidth - right.offsetWidth;
        var maxLeft = Math.min(420, space - 380 - (reviewing ? 340 : 0));
        var historyWidth = Math.max(200, Math.min(maxLeft, Number(sizes.history) || Math.min(264, width * .2)));
        var maxRight = space - (historyVisible ? historyWidth : 0) - 380;
        var reviewWidth = Math.max(340, Math.min(maxRight, Number(sizes.review) || width * .46));
        for (var [bar, key, value, min, max] of [[left, 'history', historyWidth, 200, maxLeft],
                [right, 'review', reviewWidth, 340, maxRight]]) {
            if (!bar.offsetWidth) continue;
            root.style.setProperty('--ai-' + key + '-width', Math.round(value) + 'px');
            bar.setAttribute('aria-valuemin', min);
            bar.setAttribute('aria-valuemax', max);
            bar.setAttribute('aria-valuenow', Math.round(value));
        }
    }
    function resizeBar(bar, key, direction) {
        var drag;
        function save() {
            try { localStorage.setItem('wiki.ai.widths', JSON.stringify(sizes)); } catch (_) {}
        }
        function change(value) {
            sizes[key] = Math.max(+bar.getAttribute('aria-valuemin'), Math.min(+bar.getAttribute('aria-valuemax'), value));
            layoutColumns();
        }
        bar.onpointerdown = function (e) {
            if (!e.isPrimary || e.button !== 0) return;
            bar.setPointerCapture(e.pointerId);
            drag = {id:e.pointerId, x:e.clientX, width:+bar.getAttribute('aria-valuenow')};
            root.classList.add('ai-resizing');
        };
        bar.onpointermove = function (e) {
            if (drag && e.pointerId === drag.id) change(drag.width + direction * (e.clientX - drag.x));
        };
        bar.onlostpointercapture = function () {
            drag = null;
            root.classList.remove('ai-resizing');
            save();
        };
        bar.ondblclick = function () { delete sizes[key]; layoutColumns(); save(); };
        bar.onkeydown = function (e) {
            if (e.key === 'Enter') return bar.ondblclick();
            if (!['ArrowLeft','ArrowRight','Home','End'].includes(e.key)) return;
            e.preventDefault();
            change(e.key === 'Home' ? 0 : e.key === 'End' ? Infinity :
                +bar.getAttribute('aria-valuenow') + (e.key === 'ArrowRight' ? 16 : -16) * direction);
            save();
        };
    }
    resizeBar(left, 'history', 1);
    resizeBar(right, 'review', -1);
    new ResizeObserver(layoutColumns).observe(root);
    new MutationObserver(layoutColumns).observe(root, {attributes:true, attributeFilter:['class']});
    var home = document.createComment('Wiki AI');
    root.before(home);
    function fullscreen(value) {
        if (value) document.body.appendChild(root);
        else home.after(root);
        root.classList.toggle('expanded', value);
        expand.setAttribute('aria-pressed', String(value));
    }
    function popup(id) {
        var target = id && byId(id);
        var show = target && target.hidden;
        root.querySelectorAll('.ai-pop').forEach(function (el) { el.hidden = true; });
        if (show) target.hidden = false;
        byId('ai-model-toggle').setAttribute('aria-expanded', String(!byId('ai-picker').hidden));
        byId('ai-account').setAttribute('aria-expanded', String(!byId('ai-profile').hidden));
        byId('ai-plus').setAttribute('aria-expanded', String(!byId('ai-options').hidden));
    }
    document.addEventListener('click', function (event) {
        if (!event.target.closest('#ai-history, #ai-menu')) root.classList.remove('nav-open');
        if (!event.target.closest('.ai-pop, #ai-model-toggle, #ai-account, #ai-plus, #ai-tools, #ai-more, #ai-agent-send')) popup();
    });
    byId('ai-find').onclick = function () {
        search.hidden = !search.hidden;
        if (!search.hidden) search.focus();
        else { search.value = ''; renderHistory(); }
    };
    byId('ai-profile-find').onclick = function () {
        popup();
        if (search.hidden) byId('ai-find').click();
        search.focus();
    };
    byId('ai-profile-tools').onclick = function () { byId('ai-tools').click(); };
    byId('ai-fold').onclick = function () { byId('ai-menu').click(); };
    byId('ai-account').onclick = function () { popup('ai-profile'); };
    byId('ai-plus').onclick = byId('ai-tools').onclick = function () {
        root.classList.remove('nav-open');
        popup('ai-options');
    };
    byId('ai-more').onclick = byId('ai-help').onclick = function () {
        root.classList.remove('nav-open');
        popup('ai-guide');
    };
    byId('ai-exit').onclick = function () { popup(); fullscreen(false); };
    root.querySelectorAll('[data-prompt-key]').forEach(function (el) {
        el.onclick = function () {
            root.classList.remove('nav-open');
            popup();
            byId('ai-' + el.dataset.promptKey).click();
        };
    });
    var speech;
    byId('ai-mic').onclick = async function () {
        if (speech) { speech.stop(); return; }
        clearStatus();
        var Recognition = window.SpeechRecognition || window.webkitSpeechRecognition;
        try {
            if (!Recognition || !('processLocally' in Recognition.prototype)) throw new Error();
            speech = new Recognition();
            speech.processLocally = true;
            speech.lang = document.documentElement.lang || navigator.language;
            speech.onresult = function (e) {
                input.value += e.results[0][0].transcript;
                input.oninput();
            };
            speech.onerror = function () { showStatus(msg('speech'), false); };
            speech.onend = function () { speech = null; byId('ai-mic').classList.remove('listening'); };
            speech.start();
            byId('ai-mic').classList.add('listening');
        } catch (_) { speech = null; showStatus(msg('speech'), false); }
    };
    var expand = document.getElementById('ai-expand');
    expand.onclick = function () {
        fullscreen(!root.classList.contains('expanded'));
    };
    if (tool) selectTool();
    // Keep the workspace inside the active Wiki skin until explicitly expanded.
    fullscreen(false);
    document.addEventListener('keydown', function (event) {
        if (event.key !== 'Escape') return;
        if (root.querySelector('.ai-pop:not([hidden])')) popup();
        else if (root.classList.contains('nav-open')) root.classList.remove('nav-open');
        else if (!review.hidden) showReview(false);
        else if (root.classList.contains('expanded')) expand.click();
    });
    toggle.onclick = function () { showReview(review.hidden); };
    document.getElementById('ai-back').onclick = function () { showReview(false); };
    welcome.querySelectorAll('[data-prompt]').forEach(function (button) {
        button.onclick = function () {
            clearStatus();
            input.value = button.dataset.prompt;
            input.oninput();
            input.focus();
            var index = input.value.indexOf('」');
            if (index >= 0) input.setSelectionRange(index, index);
        };
    });
    input.oninput = function () {
        input.style.height = 'auto';
        input.style.height = Math.min(input.scrollHeight + 3, 160) + 'px';
    };

    function showStatus(text, success) {
        status.textContent = text || '';
        status.className = 'form-message' + (success ? ' success' : '');
        status.hidden = !text;
    }

    function clearStatus() {
        status.hidden = true;
        status.textContent = '';
    }

    function addMessage(role, text, html) {
        var bubble = document.createElement('div');
        bubble.className = 'ai-agent-message ai-agent-message-' + role;
        var label = document.createElement('div');
        label.className = 'ai-agent-message-role';
        label.textContent = role === 'assistant' ? 'AI' : msg(role === 'user' ? 'you' : 'kind-notice');
        var body = document.createElement('div');
        body.className = 'ai-agent-message-body';
        if (html) {
            body.className += ' ai-agent-md';
            body.innerHTML = html;
        } else {
            body.textContent = text || '';
        }
        bubble.appendChild(label);
        bubble.appendChild(body);
        welcome.hidden = true;
        if (role !== 'system') {
            var action = document.createElement('button');
            action.type = 'button';
            action.className = 'ai-message-action';
            action.textContent = msg(role === 'user' ? 'reuse' : 'copy');
            action.onclick = async function () {
                if (busy) return;
                if (role === 'user') {
                    input.value = text;
                    input.oninput();
                    input.focus();
                } else {
                    try {
                        await navigator.clipboard.writeText(body.innerText);
                        action.textContent = msg('copied');
                        setTimeout(function () { action.textContent = msg('copy'); }, 1600);
                    } catch (_) { showStatus(msg('failed'), false); }
                }
            };
            bubble.appendChild(action);
        }
        messages.appendChild(bubble);
        messages.scrollTop = messages.scrollHeight;
        return body;
    }

    var activityLabels = {};
    var activityText = msg('activity').split('|');
    'title model read search list info history propose mcp tool demo running done missing failed interrupted updated results chars time legacy wait websearch webread calculate'.split(' ')
        .forEach((key, i) => { activityLabels[key] = activityText[i]; });

    function duration(ms) {
        return ms < 1000 ? ms + ' ms' : (ms / 1000).toFixed(1) + ' s';
    }

    function timeline(body, saved) {
        var panel = document.createElement('details');
        panel.className = 'ai-trace';
        var head = document.createElement('summary');
        var list = document.createElement('ol');
        panel.append(head, list);
        body.before(panel);
        var rows = new Map();
        var running = null, began = performance.now(), timer;
        function summary() {
            var total = 0;
            rows.forEach(r => { total += r.ms || 0; });
            var step = running && rows.get(running);
            panel.classList.toggle('working', !!step);
            var count = msg('steps-count').replace('{0}', rows.size);
            head.textContent = step ? activityLabels[step.kind] + ' · ' + duration(Math.round(performance.now() - began))
                : [activityLabels.title, count, total ? activityLabels.time + ' ' + duration(total) : ''].filter(Boolean).join(' · ');
        }
        function update(row) {
            var index = row.index || rows.size + 1;
            rows.set(index, row);
            if (rows.size > 200) { rows.delete(rows.keys().next().value); list.firstChild.remove(); }
            var item = list.querySelector('[data-index="' + index + '"]');
            if (!item) {
                item = document.createElement('li');
                item.dataset.index = index;
                list.appendChild(item);
            }
            item.dataset.state = row.state;
            var title = document.createElement('span');
            title.textContent = activityLabels[row.replaced ? 'updated' : row.kind] || activityLabels.tool;
            var meta = document.createElement('small');
            meta.textContent = [row.detail, row.revisionId && '#' + row.revisionId,
                row.size != null && row.size + ' ' + activityLabels.chars,
                row.count != null && row.count + ' ' + activityLabels.results,
                row.bytes != null && row.bytes + ' B'].filter(Boolean).join(' · ');
            var state = document.createElement('small');
            state.textContent = [activityLabels[row.state], row.ms != null && duration(row.ms)].filter(Boolean).join(' · ');
            item.replaceChildren(title, state, meta);
            running = row.state === 'running' ? index : null;
            clearInterval(timer);
            if (running) {
                began = performance.now();
                timer = setInterval(summary, 500);
            }
            summary();
            if (panel.open && !saved) list.scrollTop = list.scrollHeight;
        }
        if (saved) saved.forEach(update);
        else head.textContent = activityLabels.wait;
        return {
            update,
            finish: function (success) {
                clearInterval(timer);
                if (running) update({...rows.get(running), state: 'interrupted', ms: Math.round(performance.now() - began)});
                if (!success && rows.size) head.textContent += ' · ' + activityLabels.interrupted;
                if (!rows.size) panel.remove();
            }
        };
    }

    function setBusy(value) {
        busy = value;
        root.setAttribute('aria-busy', String(value));
        sourceInput.readOnly = commentInput.readOnly = value;
        if (tool) tool.disabled = term.disabled = value;
        imageButton.disabled = value;
        fileList.querySelectorAll('button').forEach(button => button.disabled = value || loadingFiles);
        sendButton.disabled = value && !activeTurn;
        sendButton.classList.toggle('generating', !!activeTurn);
        sendButton.title = activeTurn ? msg('stop') : msg('send');
        sendButton.setAttribute('aria-label', sendButton.title);
        byId('ai-mic').disabled = value;
        providerSelect.disabled = value;
        byId('ai-model-toggle').disabled = value;
        applyButton.disabled = value;
        regenerateButton.disabled = value;
        discardButton.disabled = value;
        if (applyAllButton) {
            applyAllButton.disabled = value || !!dirty();
        }
    }

    function isDemoProvider() {
        return !!providerSelect && demoProviders.indexOf(providerSelect.value) !== -1;
    }

    function updateDemoNotice() {
        input.placeholder = defaultPlaceholder;
        demoNotice.hidden = !isDemoProvider();
        updateTools();
    }

    function showSourceStatus(text, success) {
        if (!sourceStatus) {
            return;
        }
        sourceStatus.textContent = text || '';
        sourceStatus.className = 'wiki-hint' + (success ? ' success' : '');
        sourceStatus.hidden = !text;
    }

    function proposalById(id) {
        for (var index = 0; index < proposals.length; index++) {
            if (proposals[index].id === id) {
                return proposals[index];
            }
        }
        return null;
    }

    /** 渲染「待确认提案」列表（多条目），并把 keepId（若有）或第一条显示在下方面板。 */
    function renderProposals(list, keepId) {
        proposals = list || [];
        toggle.hidden = !proposals.length;
        showReview(!!proposals.length);
        if (!proposals.length) {
            listBox.hidden = true;
            listItems.innerHTML = '';
            renderProposal(null, true);
            return;
        }
        listBox.hidden = false;
        applyAllButton.hidden = proposals.length < 2;
        applyAllButton.textContent = msg(proposals.every(function (item) { return item.demo; })
            ? 'demo-apply-all' : 'apply-all');
        var keep = keepId && proposalById(keepId) ? keepId : proposals[0].id;
        listItems.innerHTML = '';
        proposals.forEach(function (proposal, index) {
            var item = document.createElement('li');
            item.className = 'ai-agent-proposal-item';
            item.setAttribute('data-proposal', proposal.id);
            var title = document.createElement('span');
            title.className = 'ai-agent-proposal-item-title';
            title.textContent = (index + 1) + '. ' + proposal.title;
            var meta = document.createElement('span');
            meta.className = 'ai-agent-proposal-item-meta';
            var parts = [proposal.creating ? (msg('new')) : (msg('edit')),
                (proposal.bytes == null ? new Blob([proposal.content || '']).size : proposal.bytes) + ' B'];
            if (proposal.skill) parts = [proposal.creating ? msg('new') : msg('edit'), proposal.skill];
            if (proposal.missingTemplates && proposal.missingTemplates.length) {
                parts.push((msg('proposal-missing-short'))
                    .replace('{0}', proposal.missingTemplates.length));
            }
            meta.textContent = parts.join(' · ');
            var apply = document.createElement('button');
            apply.type = 'button';
            apply.className = 'wiki-button ai-agent-proposal-item-apply';
            apply.textContent = msg(proposal.demo ? 'demo-apply' : 'apply-this');
            item.appendChild(title);
            item.appendChild(meta);
            if (proposal.conflict) {
                var conflict = document.createElement('span');
                conflict.className = 'ai-agent-proposal-item-conflict';
                conflict.textContent = msg('proposal-conflict-short');
                item.appendChild(conflict);
            }
            item.appendChild(apply);
            listItems.appendChild(item);
        });
        var countTemplate = msg('proposal-count-text');
        listCount.textContent = countTemplate ? countTemplate.replace('{0}', proposals.length) : '';
        renderProposal(proposalById(keep), true);
    }

    function renderProposal(proposal, silent) {
        currentProposal = proposal;
        if (listItems) {
            Array.prototype.forEach.call(listItems.querySelectorAll('.ai-agent-proposal-item'), function (item) {
                var selected = proposal !== null && item.getAttribute('data-proposal') === proposal.id;
                item.classList.toggle('selected', selected);
                item.querySelector('.ai-agent-proposal-item-apply').hidden = !selected || proposals.length === 1;
            });
        }
        if (!proposal) {
            panel.hidden = true;
            if (sourceInput) {
                sourceInput.value = '';
            }
            showSourceStatus('');
            return;
        }
        panel.hidden = false;
        panelTitle.textContent = proposal.title;
        panel.querySelector('[data-tab="source"]').hidden = !!proposal.skill;
        applyButton.textContent = msg(proposal.demo ? 'demo-apply' : 'apply');
        document.getElementById('ai-agent-save-hint').textContent = msg(proposal.skill ? 'skill-hint' : proposal.demo ? 'demo-notice' : 'save-hint');
        var parts = [];
        parts.push(proposal.creating ? (msg('new')) : (msg('edit')));
        parts.push('· ' + (msg('base')) + ' ' + (proposal.baseRevisionId == null ? '—' : proposal.baseRevisionId));
        parts.push('· ' + (msg('current')) + ' ' + (proposal.currentRevisionId == null ? '—' : proposal.currentRevisionId));
        parts.push('· ' + (msg('bytes')) + ' ' + proposal.bytes);
        if (proposal.missingTemplates && proposal.missingTemplates.length) {
            parts.push('· ' + (msg('proposal-missing'))
                .replace('{0}', proposal.missingTemplates.join(msg('list-separator'))));
        }
        panelMeta.hidden = !!proposal.demo || !!proposal.skill;
        panelMeta.textContent = parts.join(' ');
        conflictBox.hidden = !proposal.conflict;
        if (proposal.conflict) {
            conflictBox.textContent = (msg('conflict'))
                .replace('{0}', proposal.baseRevisionId).replace('{1}', proposal.currentRevisionId);
        }
        panel.querySelector('[data-panel="preview"]').innerHTML = proposal.previewHtml || '';
        panel.querySelector('[data-panel="diff"]').innerHTML = proposal.diffHtml
            || '<p class="wiki-hint">' + msg('no-old-version') + '</p>';
        if (sourceInput) {
            sourceInput.value = proposal.content || '';
        }
        showSourceStatus('');
        commentInput.value = proposal.comment || '';
        applyAllButton.disabled = busy;
        selectTab('preview');
        if (!silent) review.scrollTop = 0;
    }

    function selectTab(name) {
        Array.prototype.forEach.call(panel.querySelectorAll('.ai-agent-tab'), function (tab) {
            tab.classList.toggle('selected', tab.getAttribute('data-tab') === name);
        });
        Array.prototype.forEach.call(panel.querySelectorAll('[data-panel]'), function (view) {
            view.hidden = view.getAttribute('data-panel') !== name;
        });
    }

    panel.addEventListener('click', function (event) {
        var target = event.target;
        var tab = target && target.closest ? target.closest('.ai-agent-tab') : null;
        if (tab) {
            selectTab(tab.getAttribute('data-tab'));
        }
    });

    // 列表：点条目切换审阅，点「确认提交这个」单独提交
    listItems.addEventListener('click', function (event) {
        var target = event.target;
        if (!target || !target.closest) {
            return;
        }
        var item = target.closest('.ai-agent-proposal-item');
        if (!item) {
            return;
        }
        if (busy) return;
        var proposal = proposalById(item.getAttribute('data-proposal'));
        if (!proposal) {
            return;
        }
        if (target.closest('.ai-agent-proposal-item-apply') && proposal === currentProposal) {
            applyProposal(proposal);
            return;
        }
        if (proposal !== currentProposal && canLeave()) renderProposal(proposal);
    });

    function post(path, fields) {
        var body = new URLSearchParams();
        Object.keys(fields).forEach(function (key) {
            if (fields[key] !== null && fields[key] !== undefined) {
                body.append(key, fields[key]);
            }
        });
        return fetch(path, {
            method: 'POST',
            headers: {
                'Accept': 'application/json',
                'Content-Type': 'application/x-www-form-urlencoded; charset=UTF-8',
                'X-Requested-With': 'XMLHttpRequest'
            },
            body: body
        }).then(function (response) {
            return response.json();
        });
    }

    async function streamChat(fields, pending, trace) {
        var response = await fetch('/api/ai-agent/stream', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json', 'X-Requested-With': 'XMLHttpRequest' },
            body: JSON.stringify(fields)
        });
        if (!response.ok) throw new Error();
        var reader = response.body.pipeThrough(new TextDecoderStream()).getReader();
        var buffer = '', partial = '';
        while (true) {
            var part = await reader.read();
            if (part.done) throw new Error();
            buffer += part.value;
            var end;
            while ((end = buffer.indexOf('\n')) >= 0) {
                var line = buffer.slice(0, end).trim();
                buffer = buffer.slice(end + 1);
                if (!line) continue;
                var event = JSON.parse(line);
                if (event.result) return event.result;
                if (event.activity) {
                    trace.update(event.activity);
                    if (!partial) pending.textContent = '';
                } else if (event.delta) {
                    partial += event.delta;
                    pending.textContent = partial;
                } else if (event.step && event.step !== 'start') {
                    pending.textContent = msg('thinking') + ' · ' + event.step;
                }
                messages.scrollTop = messages.scrollHeight;
            }
        }
    }

    function chat(text) {
        if (busy) return;
        if (attachments.some(f=>f.mediaType) && !visionSelect.value && catalogs.get(providerSelect.value)?.vision?.[modelName()] === false) {
            visionSelect.focus();
            return showStatus(msg('images-unsupported'),false);
        }
        if (loadingFiles) return showStatus(msg('loading-files'), false);
        var command = /^\/(websearch|webread)[ \t]+([^\r\n]+)$/i.exec(text);
        if (command && tool && !tool.value && webButtons.length && !isDemoProvider()) {
            tool.value = '@' + command[1].toLowerCase();
            selectTool();
            term.value = command[2].trim();
            text = '';
        }
        if (!text && tool && term.value.trim() && ['@websearch', '@webread'].includes(tool.value)) {
            text = tool.parentElement.dataset.default + ' ' + term.value.trim();
        }
        if (!text && attachments.length) text = msg(attachments.some(f => !f.mediaType) ? 'file-prompt' : 'image-prompt');
        if (!text) return;

        if (tool && tool.value && !term.value.trim()) {
            showStatus(term.placeholder, false);
            term.focus();
            return;
        }
        if (!canLeave()) return;
        popup();
        input.value = '';
        input.style.height = '';
        clearStatus();
        var sent = attachments;
        var vision = sent.some(f=>f.mediaType) && visionSelect.value ? JSON.parse(visionSelect.value) : [];
        clearFiles();
        var userBubble = addMessage('user', text);
        sentFiles(userBubble,sent);
        var pending = addMessage('assistant', msg('thinking'));
        var trace = timeline(pending);
        var completed = false;
        activeTurn = Array.from(crypto.getRandomValues(new Uint8Array(16)),
            b => b.toString(16).padStart(2, '0')).join('');
        setBusy(true);
        streamChat({
            requestId: activeTurn,
            session: session,
            provider: providerSelect.value,
            model: modelOverride,
            effort: effort,
            tool: tool ? tool.value : '',
            term: term ? term.value.trim() : '',
            message: text,
            attachmentNames: sent.map(f=>f.name),
            visionProvider: vision[0] || '',
            visionModel: vision[1] || '',
            images: sent.filter(f => f.mediaType).map(({mediaType, data}) => ({mediaType, data})),
            files: sent.filter(f=>!f.mediaType).map(f=>({name:f.document ? f.name.slice(0,130)+'.txt' : f.name, data:f.data}))
        }, pending, trace).then(function (result) {
            if (!result || result.code !== 200) {
                var failed = (result && result.message) || (msg('failed'));
                pending.textContent = failed;
                showStatus(failed, false);
                return;
            }
            var data = result.data || {};
            completed = true;
            session = data.session || session;
            rememberFiles(session, activeTurn, sent);
            userBubble.textContent = sent.length ? text : data.userText || text;
            sentFiles(userBubble,sent,data.uploads);
            if (tool) { tool.value = ''; selectTool(); }
            loadHistory();
            if (data.messageHtml) {
                pending.className = 'ai-agent-message-body ai-agent-md';
                pending.innerHTML = data.messageHtml;
            } else {
                pending.textContent = data.message || '';
            }
            messages.scrollTop = messages.scrollHeight;
            var list = data.proposals || (data.proposal ? [data.proposal] : []);
            // A companion documentation page should not displace the template it describes.
            var preferred = list.at(-1);
            if (preferred && !preferred.skill && /\/doc$/i.test(preferred.title)) {
                var parentTitle = preferred.title.slice(0, -4);
                preferred = list.find(p => !p.skill && p.title === parentTitle) || preferred;
            }
            renderProposals(list, preferred?.id || '');
        }).catch(function () {
            pending.textContent = MESSAGES.networkError || msg('failed');
            showStatus(pending.textContent, false);
        }).finally(function () {
            trace.finish(completed);
            activeTurn = '';
            setBusy(false);
            if (!completed) {
                userBubble.parentElement.remove();
                pending.parentElement.remove();
                welcome.hidden = !!messages.querySelector(".ai-agent-message");
                attachments = sent;
                renderFiles();
                if (vision.length) visionSelect.value = JSON.stringify(vision);
                if (!input.value) { input.value = text; input.oninput(); }
            }
        });
    }

    sendButton.onclick = function () {
        if (activeTurn) {
            post('/api/ai-agent/stop', {requestId: activeTurn}).catch(() => showStatus(msg('failed'), false));
        } else if (input.value.trim() || attachments.length || loadingFiles || (term && term.value.trim())) chat(input.value.trim());
        else byId('ai-mic').click();
    };

    var picker = byId('ai-picker'), pickerButton = byId('ai-model-toggle');
    var modelOverride = '', effort = '', catalogs = new Map(), fetching = new Set();
    var levelIds = ['', 'none', 'minimal', 'low', 'medium', 'high', 'xhigh', 'max'];
    var levelNames = picker.dataset.levels.split('|');
    var range = byId('ai-effort'), track = byId('ai-effort-track'), levels = [];
    function currentOption() { return providerSelect.selectedOptions[0]; }
    function personal() { return currentOption()?.dataset.source === 'user'; }
    function modelName() {
        var opt = currentOption();
        return modelOverride || (isDemoProvider() ? opt.dataset.label : opt?.dataset.model) || opt?.textContent || '';
    }
    function fitPicker() {
        var space = pickerButton.getBoundingClientRect().top - root.getBoundingClientRect().top;
        picker.style.maxHeight = Math.max(110, space - 28) + 'px';
    }
    function paintPicker() {
        var name = modelName(), selected = providerSelect.value;
        var catalog = catalogs.get(selected);
        var reported = catalog?.efforts?.[name];
        var compatible = personal() && currentOption().dataset.protocol === 'openai';
        levels = !compatible ? [''] : Array.isArray(reported) ? ['', ...reported] : ['', 'low', 'medium', 'high'];
        if (!levels.includes(effort)) effort = '';
        pickerButton.firstElementChild.textContent = name;
        byId('ai-model-name').textContent = name + '  ›';
        track.hidden = byId('ai-auto').hidden = !compatible || levels.length < 2;
        range.max = levels.length - 1;
        var rail = track.firstElementChild;
        if (rail.childElementCount !== levels.length) {
            rail.replaceChildren();
            levels.forEach(function (_, index) {
                var tick = document.createElement('i');
                tick.style.left = (100 * index / Math.max(1, levels.length - 1)) + '%';
                rail.appendChild(tick);
            });
        }
        if (!track.classList.contains('dragging')) range.value = levels.indexOf(effort);
        updateEffort();
        byId('ai-refresh-models').hidden = !personal();
        byId('ai-refresh-models').disabled = fetching.has(selected);
        var rows = byId('ai-model-rows');
        rows.replaceChildren();
        function add(opt, id, title) {
            var item = document.createElement('button');
            item.type = 'button';
            item.textContent = title;
            item.title = opt.dataset.label + ' · ' + title;
            item.setAttribute('aria-pressed', String(opt.value === selected && id === (modelOverride || opt.dataset.model)));
            item.onclick = function () {
                if (busy) return;
                if (opt.value !== selected) {
                    providerSelect.value = opt.value;
                    providerSelect.onchange();
                    if (opt.value !== providerSelect.value) return;
                }
                modelOverride = id === opt.dataset.model ? '' : id;
                effort = '';
                paintPicker();
                openModels(false);
                loadModels(false);
            };
            rows.appendChild(item);
        }
        for (var opt of providerSelect.options) {
            add(opt, opt.dataset.model, demoProviders.includes(opt.value) ? opt.dataset.label : opt.dataset.model);
            if (opt.value === selected && catalog) {
                for (var id of catalog.models) {
                    if (id !== opt.dataset.model && !/embedding|reranker/i.test(id)) add(opt, id, id);
                }
            }
        }
        byId('ai-model-status').textContent = fetching.has(selected) ? '…' : catalog?.error || '';
        fillVision();
        fitPicker();
    }
    function openModels(show) {
        byId('ai-strength').hidden = show;
        byId('ai-choices').hidden = !show;
        picker.scrollTop = 0;
    }
    async function loadModels(refresh) {
        var id = providerSelect.value;
        if (!personal() || fetching.has(id) || (!refresh && catalogs.has(id))) return;
        fetching.add(id);
        paintPicker();
        try {
            var response = await fetch('/api/ai-keys/models', { method:'POST',
                headers:{'X-Requested-With':'XMLHttpRequest'}, body:new URLSearchParams({scope:'user',provider:id}) });
            var result = await response.json();
            if (result.code !== 200 || !Array.isArray(result.data.models)) throw new Error();
            catalogs.set(id, result.data);
        } catch (_) {
            catalogs.set(id, {models:[], error:picker.dataset.error});
        } finally {
            fetching.delete(id);
            if (providerSelect.value === id) paintPicker();
        }
    }
    pickerButton.onclick = function () {
        popup('ai-picker');
        if (picker.hidden) return;
        openModels(!personal() || currentOption().dataset.protocol !== 'openai');
        paintPicker();
        loadModels(false);
    };
    byId('ai-refresh-models').onclick = () => loadModels(true);
    byId('ai-model-name').onclick = () => openModels(true);
    // Keep native pointer tracking continuous. Only the nearest supported level goes to the API.
    function updateEffort() {
        var position = Number(range.value);
        effort = levels[Math.round(position)];
        var label = levelNames[levelIds.indexOf(effort)];
        pickerButton.lastElementChild.textContent = track.hidden ? '' : label;
        pickerButton.title = modelName() + (track.hidden ? '' : ' · ' + label);
        byId('ai-strength-name').textContent = label;
        range.setAttribute('aria-valuetext', label);
        track.style.setProperty('--position', (100 * position / Math.max(1, levels.length - 1)) + '%');
    }
    function snapEffort() {
        track.classList.remove('dragging');
        range.value = Math.round(Number(range.value));
        updateEffort();
    }
    byId('ai-auto').onclick = function () { range.value = 0; snapEffort(); };
    range.oninput = updateEffort;
    range.onpointermove = function (event) {
        if (event.buttons === 1) track.classList.add('dragging');
    };
    range.onchange = range.onpointerup = range.onpointercancel = range.onblur = snapEffort;
    range.onkeydown = function (event) {
        var index = Math.round(Number(range.value));
        switch (event.key) {
            case 'ArrowLeft': case 'ArrowDown': case 'PageDown': index--; break;
            case 'ArrowRight': case 'ArrowUp': case 'PageUp': index++; break;
            case 'Home': index = 0; break;
            case 'End': index = levels.length - 1; break;
            default: return;
        }
        event.preventDefault();
        range.value = index;
        snapEffort();
    };
    new ResizeObserver(fitPicker).observe(root);
    paintPicker();
    var lastProvider = providerSelect.value;
    providerSelect.onchange = function () {
        if (!canLeave()) { providerSelect.value = lastProvider; return; }
        lastProvider = providerSelect.value;
        modelOverride = effort = '';
        paintPicker();
        reset();
        updateDemoNotice();
        updateTools();
    };

    input.addEventListener('keydown', function (event) {
        if (event.key === 'Enter' && !event.shiftKey && !event.isComposing && event.keyCode !== 229) {
            event.preventDefault();
            chat(input.value.trim());
        }
    });

    /** 用当前（可能被用户改过的）Wikitext 重新渲染预览（api.php action=parse，与编辑页同一套渲染）。 */
    function refreshPreview() {
        if (!sourceInput || !currentProposal) {
            return;
        }
        var body = new URLSearchParams();
        var previewFor = currentProposal;
        var previewText = sourceInput.value;
        body.append('action', 'parse');
        body.append('format', 'json');
        body.append('formatversion', '2');
        body.append('prop', 'text');
        body.append('title', currentProposal.title);
        body.append('text', sourceInput.value);
        refreshPreviewButton.disabled = true;
        fetch('/api.php', {
            method: 'POST',
            headers: {
                'Accept': 'application/json',
                'Content-Type': 'application/x-www-form-urlencoded; charset=UTF-8',
                'X-Requested-With': 'XMLHttpRequest'
            },
            body: body
        }).then(function (response) {
            return response.json();
        }).then(function (result) {
            refreshPreviewButton.disabled = false;
            if (previewFor !== currentProposal || previewText !== sourceInput.value) return;
            var parsed = result && result.parse ? result.parse : null;
            var html = parsed ? parsed.text : '';
            if (html && typeof html === 'object') {
                html = html['*'] || '';
            }
            if (!html) {
                showSourceStatus(msg('preview-failed'), false);
                return;
            }
            panel.querySelector('[data-panel="preview"]').innerHTML = html;
            selectTab('preview');
            showSourceStatus(msg('preview-refreshed'), true);
        }).catch(function () {
            refreshPreviewButton.disabled = false;
            showSourceStatus(msg('preview-failed'), false);
        });
    }

    if (refreshPreviewButton) {
        refreshPreviewButton.addEventListener('click', refreshPreview);
    }

    /** 提交单个提案（选中的那个可带上用户改过的正文）。 */
    function applyProposal(proposal) {
        if (busy || !proposal) {
            return;
        }
        setBusy(true);
        var fields = { session: session, proposal: proposal.id, comment: commentInput.value };
        if (!proposal.skill && currentProposal && currentProposal.id === proposal.id && sourceInput) {
            fields.content = sourceInput.value;
        }
        post('/api/ai-agent/apply', fields).then(function (result) {
            setBusy(false);
            var data = (result && result.data) || {};
            if (result && result.code === 200 && data.ok) {
                showStatus(data.demo ? data.message : msg('applied').replace('{0}', data.title), true);
                linkText(addMessage('system', ''),data.message || '',data.url);
                if (data.url) linkText(status,data.message,data.url);
                loadHistory();
                renderProposals(data.remaining || proposals.filter(function (item) {
                    return item.id !== proposal.id;
                }), '');
                return;
            }
            if (data.code === 'conflict') {
                loadHistory();
                renderProposals(data.remaining || proposals, proposal.id);
                conflictBox.hidden = false;
                conflictBox.textContent = data.message || conflictBox.textContent;
                showStatus(data.message || '', false);
                return;
            }
            showStatus((result && result.message) || (msg('failed')), false);
        }).catch(function () {
            setBusy(false);
            showStatus(MESSAGES.networkError || '网络错误，请稍后重试', false);
        });
    }

    applyButton.addEventListener('click', function () {
        applyProposal(currentProposal);
    });

    /** 一键提交全部提案（多条目：正文 + 模板等）。 */
    sourceInput.oninput = commentInput.oninput = function () { applyAllButton.disabled = busy || !!dirty(); };
    function applyAll() {
        if (busy || !proposals.length || dirty()) {
            return;
        }
        var confirmText = msg(proposals.every(function (item) { return item.demo; })
            ? 'demo-apply-all-confirm' : 'apply-all-confirm')
            .replace('{0}', proposals.length);
        if (confirmText && !window.confirm(confirmText)) {
            return;
        }
        setBusy(true);
        post('/api/ai-agent/apply-all', { session: session, reviewed: proposals.map(p => p.id).join(',') }).then(function (result) {
            setBusy(false);
            var data = (result && result.data) || {};
            if (!result || result.code !== 200) {
                showStatus((result && result.message) || (msg('failed')), false);
                return;
            }
            showStatus(data.message || '', !data.failedCount);
            (data.applied || []).forEach(function (item) {
                linkText(addMessage('system', ''),item.message || msg('applied').replace('{0}', item.title),item.url);
            });
            (data.failed || []).forEach(function (item) {
                addMessage('system', '× ' + (item.title || '') + msg('label-separator') + (item.message || item.code || ''));
            });
            loadHistory();
            renderProposals(data.remaining || [], '');
        }).catch(function () {
            setBusy(false);
            showStatus(MESSAGES.networkError || '网络错误，请稍后重试', false);
        });
    }

    if (applyAllButton) {
        applyAllButton.addEventListener('click', applyAll);
    }

    regenerateButton.addEventListener('click', function () {
        if (busy || !currentProposal) {
            return;
        }
        var text = (msg('regenerate'))
            .replace('{0}', currentProposal.title);
        chat(text);
    });

    discardButton.addEventListener('click', function () {
        if (busy || !currentProposal) {
            return;
        }
        var confirmText = msg('confirm-discard');
        if (confirmText && !window.confirm(confirmText)) {
            return;
        }
        setBusy(true);
        post('/api/ai-agent/discard', { session: session, proposal: currentProposal.id }).then(function (result) {
            setBusy(false);
            var data = (result && result.data) || {};
            if (!result || result.code !== 200 || !data.ok) {
                showStatus((result && result.message) || data.message || msg('failed'), false);
                return;
            }
            showStatus(data.message || '', true);
            loadHistory();
            renderProposals(data.remaining || proposals.filter(function (item) {
                return item.id !== currentProposal.id;
            }), '');
        }).catch(function () {
            setBusy(false);
            showStatus(MESSAGES.networkError || '网络错误，请稍后重试', false);
        });
    });

    /**
     * 刷新还原：取回最近一次会话的对话记录（含 Markdown HTML）、步骤轨迹与**全部**待确认提案。
     * 会话在服务端（TTL 见配置），所以刷新页面、或者关掉标签页再回来都不会丢。
     */
    function restore(id) {
        setBusy(true);
        return fetch('/api/ai-agent/session?session=' + encodeURIComponent(id || ''), { cache: 'no-store', headers: { 'Accept': 'application/json' } })
            .then(function (response) {
                return response.json();
            })
            .then(function (result) {
                if (!result || result.code !== 200) {
                    return;
                }
                var data = result.data || {};
                reset();
                if (!data.session) return;
                session = data.session;
                if (data.provider && providerSelect) {
                    var known = false;
                    Array.prototype.forEach.call(providerSelect.options, function (option) {
                        if (option.value === data.provider) {
                            known = true;
                        }
                    });
                    if (known) {
                        lastProvider = providerSelect.value = data.provider;
                        modelOverride = personal() && data.model && data.model !== currentOption().dataset.model ? data.model : '';
                        effort = '';
                        paintPicker();
                        updateDemoNotice();
                    }
                }
                (data.messages || []).forEach(function (message) {
                    if (message.role === 'assistant') {
                        var reply = addMessage('assistant', message.text, message.html);
                        var rows = message.turn && (data.steps || []).filter(step => step.turn === message.turn);
                        if (rows && rows.length) timeline(reply, rows);
                    } else if (message.role === 'user') {
                        var past = message.batch ? previousFiles(session,message.batch) : [];
                        var body = addMessage('user',past.length ? message.text.split('\n').slice(0,-1).join('\n') : message.text);
                        sentFiles(body,past,message.uploads);
                    } else {
                        linkText(addMessage('system',''),message.text,message.url);
                    }
                });
                messages.scrollTop = messages.scrollHeight;
                renderProposals(data.proposals || (data.proposal ? [data.proposal] : []), '');
            })
            .catch(function () {
                showStatus(msg('failed'), false);
            }).finally(async function () {
                updateTools();
                await loadHistory();
                setBusy(false);
            });
    }

    updateDemoNotice();

    restore();
})();
