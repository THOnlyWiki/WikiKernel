(function () {
    'use strict';
    if (window.wikiModelPicker) return;
    window.wikiModelPicker = function (row, scope, labels) {
        var field = (name, cls) => row.querySelector('[name="' + name + '"]' + (cls ? ', .' + cls : ''));
        var model = field('model', 'ai-model-input');
        var key = field('apiKey', 'ai-key-input');
        var base = field('baseUrl', 'ai-base-input');
        if (!model || !key || row.querySelector('.ai-fetch-models')) return;
        var controls = document.createElement('div');
        controls.style.cssText = 'display:flex;flex-wrap:wrap;align-items:center;gap:.5em;margin:.55em 0;min-width:0';
        var button = document.createElement('button');
        button.type = 'button';
        button.className = 'wiki-button ai-fetch-models';
        button.textContent = labels.loadModels;
        var select = document.createElement('select');
        select.hidden = true;
        select.style.cssText = 'flex:1 1 12em;min-width:0;max-width:100%';
        select.setAttribute('aria-label', labels.chooseModel);
        var status = document.createElement('small');
        status.setAttribute('role', 'status');
        controls.append(button, select, status);
        (key.closest('label,.form-field') || key).after(controls);
        var generation = 0;
        function invalidate() {
            generation++;
            select.replaceChildren();
            select.hidden = true;
            status.textContent = '';
        }
        row.addEventListener('input', e => {
            if (e.target !== select && e.target !== model) invalidate();
        });
        row.addEventListener('ai-key-saved', invalidate);
        select.onchange = function () {
            if (select.value) {
                model.value = select.value;
                model.dispatchEvent(new Event('input', {bubbles:true}));
            }
        };
        button.onclick = async function () {
            invalidate();
            var current = generation;
            var body = new URLSearchParams({scope, provider: row.dataset.provider || field('id')?.value || '',
                baseUrl: base.value.trim(), apiKey: key.value.trim()});
            if (scope === 'site') {
                body.set('type', field('type').value);
                body.set('allowPrivate', String(field('allowPrivate').checked));
                body.set('proxy', field('proxy').value.trim());
            }
            button.disabled = true;
            status.textContent = '…';
            try {
                var res = await fetch('/api/ai-keys/models', {method:'POST', body, cache:'no-store',
                    headers:{'X-Requested-With':'XMLHttpRequest'}});
                var result = await res.json();
                if (current !== generation) return;
                if (!res.ok || result.code !== 200 || !result.data.models.length) {
                    status.textContent = result.message || labels.modelsError;
                    return;
                }
                select.add(new Option(labels.chooseModel, ''));
                result.data.models.forEach(id => select.add(new Option(id, id)));
                select.hidden = false;
                status.textContent = String(result.data.models.length);
                select.focus();
            } catch (_) {
                if (current === generation) status.textContent = labels.modelsError;
            } finally {
                button.disabled = false;
            }
        };
    };
})();
