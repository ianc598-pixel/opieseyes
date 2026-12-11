// POST /api/licence/validate — public.
// Body: { key: "OE-XXXX-XXXX-XXXX" }
// Returns whether the key is valid, plus its plan, expiry date and status.
// Never leaks other keys or customer data.
const lib = require('../../lib/licence');

module.exports = async (req, res) => {
  // The Android app calls this endpoint cross-origin (its origin is
  // https://localhost), so allow CORS. This endpoint is public and
  // returns no customer data, so a wildcard origin is safe here.
  res.setHeader('Access-Control-Allow-Origin', '*');
  res.setHeader('Access-Control-Allow-Methods', 'POST, OPTIONS');
  res.setHeader('Access-Control-Allow-Headers', 'Content-Type');
  if (req.method === 'OPTIONS') {
    res.statusCode = 204;
    return res.end();
  }
  if (req.method !== 'POST') {
    return lib.sendJson(res, 405, { error: 'Method not allowed. Use POST.' });
  }
  const body = await lib.readJsonBody(req);
  const key = lib.normalizeKey(body.key);
  if (!lib.isValidKeyFormat(key)) {
    return lib.sendJson(res, 200, {
      valid: false,
      status: 'invalid',
      message: 'That licence key is not valid. Check the key and try again.',
    });
  }

  const record = await lib.readRecord(key);

  if (!record) {
    return lib.sendJson(res, 200, {
      valid: false,
      status: 'invalid',
      message: 'That licence key was not found. Check the key and try again.',
    });
  }

  const now = new Date();
  const expiry = new Date(record.expiry);
  if (record.status === 'revoked') {
    return lib.sendJson(res, 200, {
      valid: false,
      status: 'revoked',
      plan: record.plan,
      expiry: record.expiry,
      message: 'This licence key has been revoked.',
    });
  }
  if (expiry <= now) {
    return lib.sendJson(res, 200, {
      valid: false,
      status: 'expired',
      plan: record.plan,
      expiry: record.expiry,
      message: 'This licence has expired.',
    });
  }

  return lib.sendJson(res, 200, {
    valid: true,
    status: 'active',
    plan: record.plan,
    planLabel: lib.PLANS[record.plan] ? lib.PLANS[record.plan].label : record.plan,
    expiry: record.expiry,
    message: 'Licence active.',
  });
};
