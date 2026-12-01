// SPDX-License-Identifier: Apache-2.0
'use strict';
const tls = require('node:tls');
const { randomUUID } = require('node:crypto');
const EMAIL = /^[^\s@<>\r\n]+@[^\s@<>\r\n]+\.[^\s@<>\r\n]+$/;
const base64Lines = value => Buffer.from(value, 'utf8').toString('base64').match(/.{1,76}/g)?.join('\r\n') || '';
function buildMimeMessage(message, from) {
  if (!EMAIL.test(from) || !EMAIL.test(message.to) || typeof message.subject !== 'string' ||
      /[\r\n]/.test(message.subject) || message.subject.length > 120 ||
      typeof message.text !== 'string' || typeof message.html !== 'string' ||
      Buffer.byteLength(message.text) > 16384 || Buffer.byteLength(message.html) > 65536) {
    throw new Error('Invalid email content');
  }
  // RFC 2047 words stay below 75 ASCII characters without splitting UTF-8 characters.
  const words = []; let part = '';
  for (const char of message.subject) {
    if (Buffer.byteLength(part + char) > 42) { words.push(part); part = ''; }
    part += char;
  }
  if (part) words.push(part);
  const subject = words.map(word => '=?UTF-8?B?' + Buffer.from(word).toString('base64') + '?=').join('\r\n ');
  const boundary = 'devsync-' + randomUUID();
  return ['From: DevSync Messenger <' + from + '>', 'To: <' + message.to + '>', 'Subject: ' + subject,
    'Date: ' + new Date().toUTCString(), 'Message-ID: <' + randomUUID() + '@' + from.split('@')[1] + '>',
    'MIME-Version: 1.0', 'Auto-Submitted: auto-generated',
    'Content-Type: multipart/alternative; boundary="' + boundary + '"', '',
    '--' + boundary, 'Content-Type: text/plain; charset=utf-8', 'Content-Transfer-Encoding: base64', '', base64Lines(message.text),
    '--' + boundary, 'Content-Type: text/html; charset=utf-8', 'Content-Transfer-Encoding: base64', '', base64Lines(message.html),
    '--' + boundary + '--', ''].join('\r\n');
}
function smtpMailFromEnvironment(environment = process.env) {
  if (!environment.SMTP_HOST) return null;
  const { SMTP_HOST: host, SMTP_USER: user, SMTP_PASSWORD: password, SMTP_FROM: from } = environment;
  const port = Number(environment.SMTP_PORT || 465);
  if (!user || !password || /[\0\r\n]/.test(user + password) || !EMAIL.test(from ?? '') || !Number.isInteger(port) || port < 1 || port > 65535) {
    throw new Error('Configure SMTP_HOST, SMTP_USER, SMTP_PASSWORD, SMTP_FROM and an implicit TLS port');
  }
  return async function sendMail(message) {
    const data = buildMimeMessage(message, from);
    const socket = tls.connect({ host, port, servername: host, minVersion: 'TLSv1.2', rejectUnauthorized: true });
    const deadline = setTimeout(() => socket.destroy(new Error('Mail delivery timed out')), 30000);
    let buffer = '', lines = 0, failure, pending;
    const replies = [];
    const fail = error => { failure = error; pending?.reject(error); pending = null; };
    socket.setTimeout(15000, () => socket.destroy(new Error('Mail server timeout')));
    socket.on('error', fail);
    socket.on('close', () => fail(new Error('Mail server closed the connection')));
    socket.on('data', chunk => {
      buffer += chunk.toString('utf8');
      if (buffer.length > 65536) { socket.destroy(new Error('Mail server response too large')); return; }
      while (buffer.includes('\r\n')) {
        const index = buffer.indexOf('\r\n'), line = buffer.slice(0, index); buffer = buffer.slice(index + 2);
        if (++lines > 100) { socket.destroy(new Error('Invalid mail server response')); return; }
        if (/^\d{3} /.test(line)) {
          const response = { code: Number(line.slice(0, 3)) }; lines = 0;
          if (pending) { pending.resolve(response); pending = null; } else replies.push(response);
        }
      }
    });
    async function read() {
      if (failure) throw failure;
      return replies.length ? replies.shift() : new Promise((resolve, reject) => { pending = { resolve, reject }; });
    }
    async function command(line, expected) {
      if (line != null) socket.write(line + '\r\n');
      const response = await read();
      if (!expected.includes(response.code)) throw new Error('Mail delivery was rejected by the server');
    }
    try {
      await command(null, [220]); await command('EHLO devsync.local', [250]);
      await command('AUTH PLAIN ' + Buffer.from('\0' + user + '\0' + password).toString('base64'), [235]);
      await command('MAIL FROM:<' + from + '>', [250]); await command('RCPT TO:<' + message.to + '>', [250, 251]);
      await command('DATA', [354]);
      await command(data + '\r\n.', [250]);
      socket.end('QUIT\r\n');
    } finally { clearTimeout(deadline); socket.destroy(); }
  };
}
module.exports = { smtpMailFromEnvironment, buildMimeMessage };
