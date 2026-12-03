(function () {
    'use strict';
    var form = document.getElementById('wiki-edit-form');
    if (!form) return;
    var textarea = form.querySelector('textarea[name=content]');
    var guide = document.getElementById('namespace-edit-guide');
    var prefix = 'wikikernel-namespace-transfer-';

    function getText() {
        return window.wikiCodeEditor ? window.wikiCodeEditor.getValue() : textarea.value;
    }
    if (guide) {
        document.getElementById('namespace-edit-stay').addEventListener('click', function () { guide.hidden = true; });
        document.getElementById('namespace-edit-go').addEventListener('click', async function (event) {
            var button = event.currentTarget;
            button.disabled = true;
            try {
                if (window.wikiVisualEditor && !await window.wikiVisualEditor.apply()) return;
                var token = Array.from(crypto.getRandomValues(new Uint8Array(16)), function (byte) {
                    return byte.toString(16).padStart(2, '0');
                }).join('');
                sessionStorage.setItem(prefix + token, JSON.stringify({
                    source: form.dataset.title, target: button.dataset.target,
                    text: getText(), summary: form.elements.comment.value
                }));
                // Save the original page's draft before leaving; this is not a form submission.
                window.dispatchEvent(new Event('wiki:namespace-transfer'));
                location.assign(button.dataset.url + '#namespace-transfer=' + token);
            } catch (_) {
                document.getElementById('namespace-edit-error').hidden = false;
            } finally { button.disabled = false; }
        });
    }

    var match = /^#namespace-transfer=([a-f0-9]{32})$/.exec(location.hash);
    if (!match) return;
    var key = prefix + match[1], incoming;
    try { incoming = JSON.parse(sessionStorage.getItem(key)); } catch (_) { return; }
    if (!incoming || incoming.target !== form.dataset.title || typeof incoming.text !== 'string') return;
    var panel = document.getElementById('namespace-edit-incoming');
    document.getElementById('namespace-edit-from').textContent = incoming.source;
    document.getElementById('namespace-edit-text').value = incoming.text;
    panel.hidden = false;

    function finish() {
        sessionStorage.removeItem(key);
        panel.hidden = true;
        history.replaceState(history.state, '', location.pathname + location.search);
    }
    document.getElementById('namespace-edit-use').addEventListener('click', async function () {
        if (window.wikiVisualEditor && !await window.wikiVisualEditor.apply()) return;
        if (window.wikiCodeEditor) window.wikiCodeEditor.setValue(incoming.text);
        else textarea.value = incoming.text;
        form.elements.comment.value = incoming.summary || '';
        textarea.dispatchEvent(new Event('input', {bubbles:true}));
        window.wikiEditDraft?.save();
        finish();
        if (window.wikiCodeEditor) window.wikiCodeEditor.focus();
        else textarea.focus();
    });
    document.getElementById('namespace-edit-keep').addEventListener('click', finish);
})();
