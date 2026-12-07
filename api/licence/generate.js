// POST /api/licence/generate — admin only.
// Body: { plan: "Basic" | "Pro" | "Ultimate", email?: string, adminSecret: string }
// Creates a new licence key, stores it, and returns the key.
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

  const plan = body.plan;
  if (!lib.PLANS[plan]) {
    return lib.sendJson(res, 400, { error: 'Plan must be Basic, Pro or Ultimate.' });
  }
  const email = typeof body.email === 'string' ? body.email.trim() : '';
  if (email && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) {
    return lib.sendJson(res, 400, { error: 'Email address is not valid.' });
  }

  const now = new Date();
  const expiry = lib.addMonths(now, lib.PLANS[plan].months);

  // Generate a unique key (retry on the vanishingly unlikely collision).
  let key = '';
  let exists = true;
  let attempts = 0;
  while (exists && attempts < 5) {
    attempts += 1;
    key = lib.generateKey();
    exists = await lib.recordExists(key);
  }
  if (exists) {
    return lib.sendJson(res, 500, { error: 'Could not generate a unique key. Try again.' });
  }

  const record = {
    plan,
    months: lib.PLANS[plan].months,
    price: lib.PLANS[plan].price,
    expiry: expiry.toISOString(),
    status: 'active',
    email: email || null,
    createdAt: now.toISOString(),
  };

  await put(lib.blobPathForKey(key), JSON.stringify(record), {
    access: 'public',
    contentType: 'application/json',
  });

  return lib.sendJson(res, 200, {
    key,
    plan,
    planLabel: lib.PLANS[plan].label,
    expiry: record.expiry,
    status: 'active',
    email: record.email,
  });
};
