(function () {
    'use strict';
    var messages = window.WIKI_MESSAGES || {};
    var root, snapshots = new WeakMap(), navigating = false, historyIndex = 0, restoringHistory = false, leavingPage = false;
    function signature(form) { return new URLSearchParams(new FormData(form)).toString(); }
    function trackedForms() { return Array.from(root.querySelectorAll('.site-settings-form,.access-rule-form')); }
    function dirtyForms() { return trackedForms().filter(function (form) { return signature(form) !== snapshots.get(form); }); }
    function show(text, form) {
        var box = form && form.querySelector('.form-message');
        if (!box) box = root.querySelector('#access-message');
        box.textContent = text; box.hidden = false;
    }
    async function post(url, body, form) {
        var buttons = form ? Array.from(form.querySelectorAll('button')) : [];
        buttons.forEach(function (button) { button.disabled = true; });
        try {
            var response = await fetch(url, {method:'POST', headers:{Accept:'application/json','X-Requested-With':'XMLHttpRequest'}, body:body});
            var result = await response.json();
            show(result.message || messages.operationFailed || 'auth.operationFailed', form);
            return result.code === 200;
        } catch (_) { show(messages.networkError || 'auth.networkError', form); return false; }
        finally { buttons.forEach(function (button) { button.disabled = false; }); }
    }
    function ruleBody(form) {
        var data = new URLSearchParams();
        data.set('target', form.elements.target.value); data.set('action', form.elements.action.value);
        var scope = form.querySelector('[name=scope]:checked');
        if (scope && scope.value === 'everyone') data.append('groups','*');
        if (scope && scope.value === 'groups') form.querySelectorAll('[name=groups]:checked').forEach(function (input) {data.append('groups',input.value);});
        return data;
    }
    async function refreshPart(selector) {
        var response = await fetch(location.href, {headers:{'X-Requested-With':'XMLHttpRequest'}});
        if (!response.ok) return;
        var documentCopy = new DOMParser().parseFromString(await response.text(),'text/html');
        var current = root.querySelector(selector), fresh = documentCopy.querySelector(selector);
        if (current && fresh) current.replaceWith(fresh);
    }
    async function save(form) {
        if (!form.reportValidity()) return false;
        var rule = form.classList.contains('access-rule-form');
        var body = rule ? ruleBody(form) : new URLSearchParams(new FormData(form));
        var ok = await post(rule ? '/api/access-rules' : '/api/site-settings',body,form);
        if (ok) {
            form.querySelectorAll('input[type=password]').forEach(function (input) {input.value = '';});
            snapshots.set(form, signature(form));
            if (!rule && form.querySelector('[name=plugin-section]')) {
                await refreshPart('.management-plugin-list');
                root.querySelector('#plugin-search').dispatchEvent(new Event('input'));
            }
            if (rule) {
                var summary = form.closest('tr');
                if (summary) {
                    var scope = form.querySelector('[name=scope]:checked');
                    summary.querySelector('.rule-current').textContent = scope.value === 'groups'
                        ? Array.from(form.querySelectorAll('[name=groups]:checked')).map(function (input) {return input.parentElement.textContent.trim();}).join(', ')
                        : scope.parentElement.textContent.trim();
                }
                await refreshPart('#access-rules-list');
                if (form.id === 'access-new-form') resetEditor();
            }
        }
        return ok;
    }
    async function mayLeave() {
        var dirty = dirtyForms();
        if (!dirty.length) return true;
        var dialog = root.querySelector('#management-unsaved');
        var decision = await new Promise(function (resolve) {
            function close() { dialog.removeEventListener('close',close); resolve(dialog.returnValue); }
            dialog.addEventListener('close',close);
            dialog.returnValue = 'stay'; dialog.showModal();
        });
        if (decision === 'discard') return true;
        if (decision !== 'save') return false;
        for (var form of dirty) if (!await save(form)) return false;
        return true;
    }
    async function navigate(url, replace) {
        if (navigating) return;
        navigating = true;
        var selector = root.querySelector('#management-section-select');
        try {
            if (!await mayLeave()) { selector.value = selector.querySelector('[selected]').value; return false; }
            var response = await fetch(url, {headers:{'X-Requested-With':'XMLHttpRequest'}});
            if (!response.ok) throw new Error('navigation');
            var next = new DOMParser().parseFromString(await response.text(),'text/html').querySelector('#site-management');
            if (!next) { location.assign(url); return; }
            root.replaceWith(next);
            if (!replace) history.pushState({managementIndex:++historyIndex},'',url);
            initialize();
            var heading = root.querySelector('.management-content>h2');
            heading.tabIndex = -1; heading.focus();
            return true;
        } catch (_) { show(messages.networkError || 'auth.networkError'); return false; }
        finally { navigating = false; }
    }
    function resetEditor() {
        var form = root.querySelector('#access-new-form');
        if (!form) return;
        root.querySelector('#rule-editor-title').textContent = root.querySelector('#rule-editor-title').dataset.addLabel;
        form.reset(); form.elements.target.readOnly = false; form.elements.action.disabled = false;
        root.querySelector('#rule-edit-cancel').hidden = true;
        snapshots.set(form,signature(form));
    }
    function initialize() {
        root = document.querySelector('#site-management');
        if (!root) return;
        trackedForms().forEach(function (form) { snapshots.set(form,signature(form)); });
        root.addEventListener('change',function (event) {
            if (event.target.matches('[name=groups]') && event.target.checked) event.target.form.querySelector('[name=scope][value=groups]').checked = true;
        });
        root.addEventListener('submit',async function (event) {
            var form = event.target;
            event.preventDefault();
            if (form.id === 'redis-test-form') {
                await post('/api/site-settings/redis/test',new URLSearchParams(new FormData(form)),form);
            } else await save(form);
        });
        root.addEventListener('click',async function (event) {
            var dialogButton = event.target.closest('#management-unsaved button');
            if (dialogButton) {root.querySelector('#management-unsaved').close(dialogButton.value); return;}
            var link = event.target.closest('.management-nav a,.management-plugin');
            if (link && !event.ctrlKey && !event.metaKey && !event.shiftKey && event.button === 0) {
                if (!link.href.includes('section=')) {
                    event.preventDefault(); if (await mayLeave()) { leavingPage = true; location.assign(link.href); }
                } else {event.preventDefault(); navigate(link.href);}
                return;
            }
            var button = event.target.closest('.access-rule-delete,.access-rule-edit,#rule-edit-cancel');
            if (!button) return;
            if (button.id === 'rule-edit-cancel') {resetEditor(); return;}
            if (button.classList.contains('access-rule-delete')) {
                button.disabled = true;
                if (await post('/api/access-rules/delete',new URLSearchParams({id:button.dataset.id}),null)) await refreshPart('#access-rules-list');
                button.disabled = false; return;
            }
            var form = root.querySelector('#access-new-form');
            if (signature(form) !== snapshots.get(form) && !await mayLeave()) return;
            resetEditor();
            form.elements.target.value = button.dataset.target; form.elements.target.readOnly = true;
            form.elements.action.value = button.dataset.action; form.elements.action.disabled = true;
            form.querySelectorAll('[name=scope]').forEach(function (input) {input.checked = input.value === button.dataset.scope;});
            var groups = (button.dataset.groups || '').split('|');
            form.querySelectorAll('[name=groups]').forEach(function (input) {input.checked = groups.includes(input.value);});
            snapshots.set(form,signature(form));
            root.querySelector('#rule-editor-title').textContent = root.querySelector('#rule-editor-title').dataset.editLabel;
            root.querySelector('#rule-edit-cancel').hidden = false;
            form.elements.target.focus();
        });
        root.querySelector('#management-section-select').addEventListener('change',function (event) {navigate(event.target.value);});
        var search = root.querySelector('#plugin-search'), filter = root.querySelector('#plugin-filter');
        function filterPlugins() {
            var visible = 0;
            root.querySelectorAll('.management-plugin').forEach(function (item) {
                item.hidden = !(item.dataset.search || item.textContent).toLocaleLowerCase().includes(search.value.toLocaleLowerCase()) || (filter.value !== 'all' && item.dataset.enabled !== filter.value);
                if (!item.hidden) visible++;
            });
            root.querySelector('#plugin-empty').hidden = visible > 0;
        }
        if (search) {search.addEventListener('input',filterPlugins); filter.addEventListener('change',filterPlugins); filterPlugins();}
    }
    initialize();
    window.addEventListener('beforeunload',function (event) {if (root && !leavingPage && dirtyForms().length) {event.preventDefault(); event.returnValue = '';}});
    if (root) history.replaceState({managementIndex:historyIndex},'',location.href);
    window.addEventListener('popstate',async function (event) {
        if (!root || restoringHistory) {restoringHistory = false; return;}
        var targetIndex = event.state && event.state.managementIndex;
        var previousIndex = historyIndex;
        if (await navigate(location.href,true)) historyIndex = targetIndex;
        else if (typeof targetIndex === 'number') {
            restoringHistory = true;
            history.go(previousIndex - targetIndex);
        }
    });
})();
