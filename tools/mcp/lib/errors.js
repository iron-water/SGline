'use strict';

/*
 * 工具层统一错误：code 给机器判断，message 说明发生了什么，hint 说明下一步做什么。
 * 失败不假装成功：每个工具都把 ToolError 折成 { ok:false, error:{code,message,hint} }。
 */
class ToolError extends Error {
  constructor(code, message, hint, extra) {
    super(message);
    this.name = 'ToolError';
    this.code = code;
    this.hint = hint || '';
    if (extra && typeof extra === 'object') Object.assign(this, extra);
  }

  toJSON() {
    const out = { code: this.code, message: this.message };
    if (this.hint) out.hint = this.hint;
    for (const key of ['status', 'retryAfter', 'details']) {
      if (this[key] !== undefined) out[key] = this[key];
    }
    return out;
  }
}

module.exports = { ToolError };
