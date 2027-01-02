// Runs inside the server's page, before its own scripts, and ties it to the app. It works
// with any version of the server: the page only has to know about `castleApp` to offer
// "Change server" and to receive files shared from other apps.
(function () {
  if (window !== window.top || window.castleApp) return;
  var native = window.castleNative;
  var CHUNK = 1 << 20;

  function tell(message) {
    native.postMessage(JSON.stringify(message));
  }

  // --- back button: closes the dialog on top, as Esc does -----------------------------

  var dialogs = [];
  var showModal = HTMLDialogElement.prototype.showModal;
  HTMLDialogElement.prototype.showModal = function () {
    showModal.call(this);
    dialogs = dialogs.filter(function (dialog) { return dialog !== this; }, this);
    dialogs.push(this);
  };

  function topDialog() {
    dialogs = dialogs.filter(function (dialog) { return dialog.open && dialog.isConnected; });
    return dialogs[dialogs.length - 1] || null;
  }

  // Whether there was something to go back from. What isn't a dialog is the page's to close, by
  // cancelling the event. A dialog that refuses to close (the login)
  // doesn't count, unless it refused by asking something in another dialog.
  function back() {
    var dialog = topDialog();
    if (!dialog) return !window.dispatchEvent(new CustomEvent('castle:back', { cancelable: true }));
    if (dialog.requestClose) dialog.requestClose();
    else if (dialog.dispatchEvent(new Event('cancel', { cancelable: true }))) dialog.close();
    return topDialog() !== dialog;
  }

  // --- files: what a browser does with them and a WebView doesn't ---------------------

  // Files made in the page (blob:) go to the app in pieces, each sent after the last one is written.
  var saving = Promise.resolve();

  function answered() {
    return new Promise(function (resolve, reject) {
      native.onmessage = function (ev) {
        if (ev.data === 'ok') resolve(); else reject(new Error(ev.data));
      };
    });
  }

  function send(blob, offset) {
    if (offset >= blob.size) return Promise.resolve();
    return blob.slice(offset, offset + CHUNK).arrayBuffer().then(function (piece) {
      var written = answered();
      native.postMessage(piece);
      return written;
    }).then(function () {
      return send(blob, offset + CHUNK);
    });
  }

  function save(name, reading) {
    saving = saving.then(function () { return reading; }).then(function (blob) {
      var begun = answered();
      tell({ type: 'save', name: name, mime: blob.type });
      return begun.then(function () { return send(blob, 0); });
    }).then(function () {
      tell({ type: 'save-end' });
    }).catch(function () {
      tell({ type: 'save-failed' });
    });
  }

  document.addEventListener('click', function (ev) {
    var link = ev.target.closest && ev.target.closest('a[href]');
    if (!link) return;
    if (link.protocol === 'blob:') {
      ev.preventDefault();
      // Read right away: the page may revoke the URL as soon as the click returns.
      save(link.download, fetch(link.href).then(function (res) { return res.blob(); }));
    } else if (link.target === '_blank' && link.origin === location.origin) {
      ev.preventDefault();
      tell({ type: 'open', url: link.href });
    }
  }, true);

  // --- the system bars take the page's color ------------------------------------------

  document.addEventListener('DOMContentLoaded', function () {
    var meta = document.querySelector('meta[name="theme-color"]');
    if (!meta) return;
    function report() { tell({ type: 'color', value: meta.content }); }
    new MutationObserver(report).observe(meta, { attributes: true, attributeFilter: ['content'] });
    report();
  });

  window.castleApp = {
    changeServer: function () { tell({ type: 'change-server' }); },

    // Called by the app.
    back: back,
    idle: function () { return !topDialog(); },
    // `files`: [{ name, type, url }]. The page takes them by cancelling the event.
    share: function (files) {
      return !window.dispatchEvent(new CustomEvent('castle:share', { cancelable: true, detail: { files: files } }));
    }
  };
})();
