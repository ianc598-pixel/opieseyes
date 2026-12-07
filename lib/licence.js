// Shared licence helpers for the OpiesEyes licence API.
// Used by api/licence/validate.js, generate.js and revoke.js.
const crypto = require('crypto');
const { head } = require('@vercel/blob');

const PLANS = {
  Basic: { months: 3, price: 99, label: 'Basic — 3 months — $99' },
  Pro: { months: 6, price: 199, label: 'Pro — 6 months — $199' },
  Ultimate: { months: 12, price: 349, label: 'Ultimate — 12 months — $349' },
};

// Characters that are unambiguous when typed (no 0/O, no 1/I).
const KEY_CHARS = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';

function normalizeKey(raw) {
  return String(raw || '').trim().toUpperCase().replace(/[\s-]/g, (m) => (m === '-' ? '-' : ''));
}

function isValidKeyFormat(key) {
  return /^OE-[A-Z0-9]{4}-[A-Z0-9]{4}-[A-Z0-9]{4}$/.test(key);
}

function generateKey() {
  const pick = () => KEY_CHARS[crypto.randomInt(0, KEY_CHARS.length)];
  const group = () => pick() + pick() + pick() + pick();
  return 'OE-' + group() + '-' + group() + '-' + group();
}

function hashKey(key) {
  return crypto.createHash('sha256').update(key, 'utf8').digest('hex');
}

function blobPathForKey(key) {
  return 'licences/' + hashKey(key) + '.json';
}

// Read a licence record from the Blob store by key.
// Returns the record object, or null if the key has no record.
// (Uses head() to resolve the blob URL, then fetch() to read it — the
// @vercel/blob SDK has no direct "get content by pathname" helper.)
async function readRecord(key) {
  try {
    const meta = await head(blobPathForKey(key), { access: 'public' });
    if (!meta || !meta.downloadUrl) return null;
    const res = await fetch(meta.downloadUrl);
    if (!res.ok) return null;
    return await res.json();
  } catch (e) {
    return null;
  }
}

// True if a licence record already exists for this key.
async function recordExists(key) {
  try {
    await head(blobPathForKey(key), { access: 'public' });
    return true;
  } catch (e) {
    return false;
  }
}

function addMonths(date, months) {
  const d = new Date(date);
  d.setMonth(d.getMonth() + months);
  return d;
}

function readJsonBody(req) {
  return new Promise((resolve) => {
    if (req.body !== undefined && req.body !== null) {
      if (typeof req.body === 'object') return resolve(req.body);
      if (typeof req.body === 'string') {
        try { return resolve(JSON.parse(req.body)); } catch (e) { return resolve({}); }
      }
    }
    let data = '';
    req.on('data', (chunk) => { data += chunk; });
    req.on('end', () => {
      try { resolve(data ? JSON.parse(data) : {}); } catch (e) { resolve({}); }
    });
    req.on('error', () => resolve({}));
  });
}

function sendJson(res, status, obj) {
  res.statusCode = status;
  res.setHeader('Content-Type', 'application/json');
  res.end(JSON.stringify(obj));
}

// Constant-time string comparison (avoids timing leaks on the admin secret).
function safeEqual(a, b) {
  const ba = Buffer.from(String(a || ''), 'utf8');
  const bb = Buffer.from(String(b || ''), 'utf8');
  if (ba.length !== bb.length) return false;
  return crypto.timingSafeEqual(ba, bb);
}

module.exports = {
  PLANS,
  normalizeKey,
  isValidKeyFormat,
  generateKey,
  hashKey,
  blobPathForKey,
  readRecord,
  recordExists,
  addMonths,
  readJsonBody,
  sendJson,
  safeEqual,
};
