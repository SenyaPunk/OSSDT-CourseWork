// SPDX-License-Identifier: Apache-2.0
'use strict';

const fs = require('node:fs');
const path = require('node:path');
const { randomUUID } = require('node:crypto');
const { seed } = require('../seed');
const { validateStore } = require('./validation');
const renameDelays = process.platform === 'win32' ? [15, 30, 60, 120, 0] : [0];
const renamePause = new Int32Array(new SharedArrayBuffer(4));

/** Single-process educational adapter. Replace this boundary with transactions when adding a DB. */
class JsonStore {
  constructor(storePath) {
    this.storePath = storePath;
    this.listeners = new Set();
    try {
      this.data = JSON.parse(fs.readFileSync(storePath, 'utf8'));
    } catch (error) {
      if (error.code !== 'ENOENT') throw error;
      this.data = seed();
      this.persist(this.data);
    }
    validateStore(this.data);
  }

  persist(next) {
    fs.mkdirSync(path.dirname(this.storePath), { recursive: true });
    const temporary = `${this.storePath}.${randomUUID()}.tmp`;
    try {
      fs.writeFileSync(temporary, JSON.stringify(next, null, 2), { encoding: 'utf8', mode: 0o600, flag: 'wx' });
      for (const delay of renameDelays) {
        try {
          fs.renameSync(temporary, this.storePath);
          break;
        } catch (error) {
          if (!delay || !['EBUSY', 'EPERM', 'EACCES'].includes(error.code)) throw error;
          // A short Windows sharing lock may clear before the next atomic replace.
          Atomics.wait(renamePause, 0, 0, delay);
        }
      }
    } finally {
      // Exact temporary file owned by this write, never the user store or a computed directory tree.
      if (fs.existsSync(temporary)) fs.unlinkSync(temporary);
    }
  }

  append(message) {
    const next = { ...this.data, messages: [...this.data.messages, message] };
    this.replace(next);
  }

  onCommit(listener) {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }

  replace(next) {
    validateStore(next);
    this.persist(next);
    const previous = this.data;
    this.data = next;
    for (const listener of this.listeners) listener(previous, next);
  }
}

module.exports = { JsonStore };
