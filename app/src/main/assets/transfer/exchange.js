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
  const errors = Object.freeze({
    bad_code: '配對碼不正確。',
    bad_pair_body: '請輸入平板上的六位數配對碼。',
    pair_used: '這次的配對已使用。請在平板重新開啟互傳。',
    pair_required: '連線已失效。請在平板重新開啟互傳。',
    session_expired: '連線已到期。請在平板重新開啟互傳。',
    nothing_to_export: '平板目前沒有可取走的內容。',
    unsupported_media_type: '請選擇 PNG、JPEG、WebP、GIF 或 PDF。',
    body_too_large: '檔案超過 16 MiB，或文字超過 256 KiB。',
    export_too_large: '匯出內容超過 32 MiB。',
    invalid_content: '平板無法讀取這份內容。',
    busy: '平板正在處理另一筆互傳，請稍後再試。',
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
      throw new Error(`操作太頻繁，請等 ${seconds} 秒後再試。`);
    }
    throw new Error(errors[body?.error] || '平板無法完成操作。');
  }

  async function run(work) {
    if (busy) return;
    busy = true;
    updateControls();
    try {
      await work();
    } catch (error) {
      const connectionError = error instanceof TypeError || error.name === 'TimeoutError';
      message(connectionError ? '無法連到平板，請確認平板仍開著互傳。' : error.message, true);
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
      message('正在配對…');
      const response = await request('/api/pair', {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ code: offered }),
      });
      const session = await response.json();
      token = session.token;
      expiration = window.setTimeout(() => {
        endSession();
        message(errors.session_expired, true);
      }, session.expiresIn * 1000);
      message('已連線。');
    });
  });

  disconnect.addEventListener('click', () => {
    void run(async () => {
      try {
        await request('/api/pair', { method: 'DELETE' });
        message('已斷開。');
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
      message('每次請選擇一個檔案。', true);
      return;
    }
    const file = files[0];
    const type = file.type || media[file.name.split('.').pop().toLowerCase()];
    if (!Object.values(media).includes(type)) {
      message(errors.unsupported_media_type, true);
      return;
    }
    if (!file.size || file.size > fileLimit) {
      message('請選擇 16 MiB 以內且有內容的檔案。', true);
      return;
    }
    const pinned = pin.checked;
    void run(async () => {
      message('正在傳送檔案…');
      await upload(file, type, pinned);
      message(pinned ? '已釘成題目。' : '已傳到平板。');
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
      message('文字上限為 256 KiB。', true);
      return;
    }
    const pinned = pin.checked;
    void run(async () => {
      message('正在傳送文字…');
      await upload(value, 'text/plain; charset=utf-8', pinned);
      text.value = '';
      message(pinned ? '已釘成題目。' : '已傳到平板。');
    });
  });

  for (const button of document.querySelectorAll('[data-format]')) {
    button.addEventListener('click', () => {
      if (!token) return;
      const format = button.dataset.format;
      void run(async () => {
        message('正在向平板取檔…');
        const response = await request(`/api/download?type=${format}`);
        const objectUrl = URL.createObjectURL(await response.blob());
        const link = document.createElement('a');
        link.href = objectUrl;
        link.download = `sgline.${format}`;
        document.body.append(link);
        link.click();
        link.remove();
        window.setTimeout(() => URL.revokeObjectURL(objectUrl), 1000);
        message('下載已開始。');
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
