// POST /api/licence/revoke — admin only.
// Body: { key: "OE-XXXX-XXXX-XXXX", adminSecret: string }
// Marks a licence key as revoked so it can no longer be used.
// Protected by the LICENCE_ADMIN_SECRET environment variable.
const { put } = require('@vercel/blob');
const lib = require('../../lib/licence');

module.exports = async (req, res) => {
  if (req.method !== 'POST') {
    return lib.sendJson(res, 405, { error: 'Method not allowed. Use POST.' });
  }
  const body = await lib.readJsonBody(req);
  const secret = process.env.LICENCE_ADMIN_SECRET || '';
  if (!secret || !lib.safeEqual(body.adminSecret, secret)) {
    return lib.sendJson(res, 401, { error: 'Unauthorized.' });
  }

  const key = lib.normalizeKey(body.key);
  if (!lib.isValidKeyFormat(key)) {
    return lib.sendJson(res, 400, { error: 'Licence key format is not valid.' });
  }

  const record = await lib.readRecord(key);
  if (!record) {
    return lib.sendJson(res, 200, { revoked: false, reason: 'not_found', message: 'That licence key was not found.' });
  }

  record.status = 'revoked';
  await put(lib.blobPathForKey(key), JSON.stringify(record), {
    access: 'public',
    contentType: 'application/json',
    allowOverwrite: true,
  });

  return lib.sendJson(res, 200, {
    revoked: true,
    key,
    plan: record.plan,
    expiry: record.expiry,
    message: 'Licence key revoked.',
  });
};
