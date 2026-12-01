// SPDX-License-Identifier: Apache-2.0
'use strict';
const escapeHtml = value => String(value).replace(/[&<>"']/g, char => ({
  '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;',
})[char]);

/** Original DevSync artwork in HTML/CSS; no external assets, fonts or tracking pixels. */
function accountEmail({ name, code, kind, minutes }) {
  const verify = kind === 'verify';
  const title = verify ? 'Подтвердите вашу почту' : 'Восстановление доступа';
  const intro = verify ? 'Остался один шаг до вашей команды. Введите этот код в приложении DevSync Messenger:' :
    'Чтобы изменить пароль, введите этот код в приложении DevSync Messenger:';
  const text = `DevSync Messenger\n\nЗдравствуйте, ${name}!\n${title}\n${intro}\n\n${code}\n\nКод действует ${minutes} минут и используется один раз. Никому его не сообщайте.\nЕсли вы не запрашивали это письмо, просто проигнорируйте его.`;
  const html = `<!doctype html><html lang="ru"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"></head>
<body style="margin:0;padding:0;background:#eef3f8;font-family:Arial,Helvetica,sans-serif;color:#172333">
<div style="display:none;max-height:0;overflow:hidden">Код для DevSync Messenger. Действует ${minutes} минут.</div>
<table role="presentation" width="100%" cellspacing="0" cellpadding="0" style="padding:32px 16px"><tr><td align="center">
<table role="presentation" width="100%" cellspacing="0" cellpadding="0" style="max-width:560px;background:#ffffff;border-radius:24px;overflow:hidden">
<tr><td style="padding:28px 32px;background:#0d131c;color:#f5f7fa;font-size:23px;font-weight:bold">Dev<span style="color:#19b8e6">Sync</span><span style="font-size:12px;font-weight:normal;color:#aab6c5"> &nbsp; MESSENGER</span></td></tr>
<tr><td style="padding:32px"><p style="margin:0 0 12px;color:#607187">Здравствуйте, ${escapeHtml(name)}!</p>
<h1 style="margin:0 0 16px;font-size:26px;line-height:1.25">${title}</h1><p style="margin:0 0 24px;font-size:16px;line-height:1.6">${intro}</p>
<div style="padding:22px 12px;background:#e8f8fc;border:1px solid #b9e8f3;border-radius:16px;text-align:center;font-size:${verify ? 36 : 18}px;font-weight:bold;letter-spacing:${verify ? 8 : 1}px;color:#09647c;word-break:break-all">${escapeHtml(code)}</div>
<p style="margin:20px 0 0;color:#607187;font-size:14px;line-height:1.6">Код действует <strong>${minutes} минут</strong> и используется один раз. Никому его не сообщайте.</p>
<hr style="border:0;border-top:1px solid #e7edf3;margin:28px 0"><p style="margin:0;color:#607187;font-size:13px;line-height:1.6">Если вы не запрашивали это письмо, просто проигнорируйте его. Отвечать на письмо не нужно.</p></td></tr>
</table><p style="font-size:12px;color:#728296;text-align:center">DevSync Messenger · Пространство вашей команды</p>
</td></tr></table></body></html>`;
  return { subject: verify ? 'DevSync — подтверждение почты' : 'DevSync — восстановление доступа', text, html };
}
module.exports = { accountEmail };
