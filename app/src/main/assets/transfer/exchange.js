(() => {
  'use strict';

  const get = id => document.getElementById(id);
  const pairForm = get('pair-form');
  const code = get('code');
  const pairButton = get('pair');
  const disconnect = get('disconnect');
  const status = get('status');
  const transfer = get('transfer');
  const pin = get('pin');
  const drop = get('drop');
  const picker = get('file');
  const text = get('text');
  const fileLimit = 16 * 1024 * 1024;
  const textLimit = 256 * 1024;
  const media = Object.freeze({
    png: 'image/png', jpg: 'image/jpeg', jpeg: 'image/jpeg', webp: 'image/webp',
    gif: 'image/gif', pdf: 'application/pdf',
  });
  const textFor = (zh, en) => document.documentElement.lang === 'en' ? en : zh;
  const errors = Object.freeze({
    bad_code: textFor('配对码不正确。', 'Incorrect pairing code.'),
    bad_pair_body: textFor('请输入平板上的六位配对码。', 'Enter the six-digit code on the tablet.'),
    pair_used: textFor('此配对码已使用。请在平板上重新开启互传。', 'This code was used. Restart transfer on the tablet.'),
    pair_required: textFor('连接已失效。请在平板上重新开启互传。', 'Connection lost. Restart transfer on the tablet.'),
    session_expired: textFor('连接已到期。请在平板上重新开启互传。', 'Connection expired. Restart transfer on the tablet.'),
    nothing_to_export: textFor('平板没有可下载的内容。', 'Nothing is available to download.'),
    unsupported_media_type: textFor('请选择 PNG、JPEG、WebP、GIF 或 PDF。', 'Choose PNG, JPEG, WebP, GIF or PDF.'),
    body_too_large: textFor('文件超过 16 MiB，或文字超过 256 KiB。', 'File exceeds 16 MiB or text exceeds 256 KiB.'),
    export_too_large: textFor('导出内容超过 32 MiB。', 'Export exceeds 32 MiB.'),
    invalid_content: textFor('平板无法读取此内容。', 'The tablet could not read the content.'),
    busy: textFor('平板正忙，请稍后再试。', 'The tablet is busy. Try again shortly.'),
  });
  let token = '';
  let expiration;
  let busy = false;

  function message(value, error = false) {
    status.textContent = value;
    status.dataset.error = String(error);
  }

  function updateControls() {
    pairForm.hidden = Boolean(token);
    pairButton.disabled = busy;
    code.disabled = busy;
    disconnect.hidden = !token;
    disconnect.disabled = busy;
    transfer.hidden = !token;
    transfer.disabled = !token || busy;
  }

  function endSession() {
    token = '';
    window.clearTimeout(expiration);
    picker.value = '';
    text.value = '';
    pin.checked = false;
    updateControls();
  }

  async function request(path, options = {}) {
    const headers = new Headers(options.headers);
    if (token) headers.set('Authorization', `Bearer ${token}`);
    const response = await fetch(path, {
      ...options, headers, cache: 'no-store', redirect: 'error', credentials: 'omit',
      signal: AbortSignal.timeout(32_000),
    });
    if (response.ok) return response;
    const body = await response.json().catch(() => ({}));
    if (path !== '/api/pair' && response.status === 401) endSession();
    if (response.status === 429) {
      const seconds = Number(response.headers.get('Retry-After')) || 60;
      throw new Error(textFor(`操作过于频繁，请在 ${seconds} 秒后重试。`, `Too many requests. Try again in ${seconds} s.`));
    }
    throw new Error(errors[body?.error] || textFor('平板无法完成操作。', 'The tablet could not complete the action.'));
  }

  async function run(work) {
    if (busy) return;
    busy = true;
    updateControls();
    try {
      await work();
    } catch (error) {
      const connectionError = error instanceof TypeError || error.name === 'TimeoutError';
      message(connectionError ? textFor('无法连接平板，请确认平板已开启互传。', 'Could not connect. Check that transfer is still open on the tablet.') : error.message, true);
    } finally {
      busy = false;
      updateControls();
    }
  }

  pairForm.addEventListener('submit', event => {
    event.preventDefault();
    const offered = code.value.trim();
    if (!/^[0-9]{6}$/.test(offered)) {
      message(errors.bad_pair_body, true);
      return;
    }
    code.value = '';
    void run(async () => {
      message(textFor('正在配对…', 'Pairing…'));
      const response = await request('/api/pair', {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ code: offered }),
      });
      const session = await response.json();
      token = session.token;
      expiration = window.setTimeout(() => {
        endSession();
        message(errors.session_expired, true);
      }, session.expiresIn * 1000);
      message(textFor('已连接。', 'Connected.'));
    });
  });

  disconnect.addEventListener('click', () => {
    void run(async () => {
      try {
        await request('/api/pair', { method: 'DELETE' });
        message(textFor('已断开。', 'Disconnected.'));
      } finally {
        endSession();
      }
    });
  });

  function upload(body, type, pinned) {
    return request('/api/upload', {
      method: 'POST', headers: { 'Content-Type': type, 'X-SGline-Pin': String(pinned) }, body,
    });
  }

  function sendFile(files) {
    if (!token || busy || !files.length) return;
    if (files.length !== 1) {
      message(textFor('每次请选择一个文件。', 'Choose one file at a time.'), true);
      return;
    }
    const file = files[0];
    const type = file.type || media[file.name.split('.').pop().toLowerCase()];
    if (!Object.values(media).includes(type)) {
      message(errors.unsupported_media_type, true);
      return;
    }
    if (!file.size || file.size > fileLimit) {
      message(textFor('请选择不超过 16 MiB 的非空文件。', 'Choose a nonempty file up to 16 MiB.'), true);
      return;
    }
    const pinned = pin.checked;
    void run(async () => {
      message(textFor('正在发送文件…', 'Sending file…'));
      await upload(file, type, pinned);
      message(pinned ? textFor('已钉为题目。', 'Pinned as a question.') : textFor('已发送到平板。', 'Sent to the tablet.'));
    });
  }

  get('pick').addEventListener('click', () => picker.click());
  picker.addEventListener('change', () => {
    sendFile(picker.files);
    picker.value = '';
  });
  drop.addEventListener('dragover', event => {
    event.preventDefault();
    if (token && !busy) drop.classList.add('dragging');
  });
  drop.addEventListener('dragleave', event => {
    if (!drop.contains(event.relatedTarget)) drop.classList.remove('dragging');
  });
  drop.addEventListener('drop', event => {
    event.preventDefault();
    drop.classList.remove('dragging');
    sendFile(event.dataTransfer.files);
  });
  document.addEventListener('dragover', event => {
    if (event.dataTransfer?.types.includes('Files')) event.preventDefault();
  });
  document.addEventListener('drop', event => {
    if (event.dataTransfer?.files.length) event.preventDefault();
  });
  document.addEventListener('paste', event => {
    const files = event.clipboardData?.files;
    if (!token || !files?.length) return;
    event.preventDefault();
    sendFile(files);
  });

  get('text-form').addEventListener('submit', event => {
    event.preventDefault();
    if (!token) return;
    const value = text.value;
    if (!value.trim()) return;
    if (new TextEncoder().encode(value).length > textLimit) {
      message(textFor('文字上限为 256 KiB。', 'Text is limited to 256 KiB.'), true);
      return;
    }
    const pinned = pin.checked;
    void run(async () => {
      message(textFor('正在发送文字…', 'Sending text…'));
      await upload(value, 'text/plain; charset=utf-8', pinned);
      text.value = '';
      message(pinned ? textFor('已钉为题目。', 'Pinned as a question.') : textFor('已发送到平板。', 'Sent to the tablet.'));
    });
  });

  for (const button of document.querySelectorAll('[data-format]')) {
    button.addEventListener('click', () => {
      if (!token) return;
      const format = button.dataset.format;
      void run(async () => {
        message(textFor('正在从平板下载…', 'Downloading…'));
        const response = await request(`/api/download?type=${format}`);
        const objectUrl = URL.createObjectURL(await response.blob());
        const link = document.createElement('a');
        link.href = objectUrl;
        link.download = `sgline.${format}`;
        document.body.append(link);
        link.click();
        link.remove();
        window.setTimeout(() => URL.revokeObjectURL(objectUrl), 1000);
        message(textFor('下载已开始。', 'Download started.'));
      });
    });
  }

  window.addEventListener('pagehide', () => {
    if (!token) return;
    void fetch('/api/pair', {
      method: 'DELETE', headers: { Authorization: `Bearer ${token}` }, keepalive: true,
      redirect: 'error', credentials: 'omit',
    }).catch(() => {});
    endSession();
    message(errors.pair_used, true);
  });
})();
