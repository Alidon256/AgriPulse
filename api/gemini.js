// Server-side proxy for Gemini. The API key is read from the GEMINI_API_KEY
// environment variable on Vercel and never reaches the Android, desktop or web clients.

const MODEL = "gemini-3.5-flash";
const GEMINI_URL = `https://generativelanguage.googleapis.com/v1beta/models/${MODEL}:generateContent`;
const MAX_BODY_BYTES = 4 * 1024 * 1024; // Vercel caps request bodies at 4.5 MB
const MAX_PARTS = 8;
const RATE_LIMIT = 30; // requests per IP per window
const RATE_WINDOW_MS = 60 * 1000;

// Best-effort limiter: each warm function instance keeps its own counts.
const hits = new Map();

function isRateLimited(ip) {
  const now = Date.now();
  const entry = hits.get(ip);
  if (!entry || now - entry.start > RATE_WINDOW_MS) {
    hits.set(ip, { start: now, count: 1 });
    return false;
  }
  entry.count += 1;
  return entry.count > RATE_LIMIT;
}

function sendError(res, status, message) {
  res.status(status).json({ error: { code: status, message, status: "PROXY_ERROR" } });
}

// Only forward plain text and inline image parts; anything else is dropped.
function sanitizeContents(contents) {
  if (!Array.isArray(contents) || contents.length === 0 || contents.length > 4) return null;
  const clean = [];
  for (const item of contents) {
    const parts = Array.isArray(item?.parts) ? item.parts.slice(0, MAX_PARTS) : [];
    const safeParts = parts
      .map((p) => {
        if (typeof p?.text === "string") return { text: p.text.slice(0, 20000) };
        const d = p?.inlineData;
        if (d && typeof d.mimeType === "string" && d.mimeType.startsWith("image/") && typeof d.data === "string") {
          return { inlineData: { mimeType: d.mimeType, data: d.data } };
        }
        return null;
      })
      .filter(Boolean);
    if (safeParts.length === 0) return null;
    clean.push({ parts: safeParts });
  }
  return clean;
}

module.exports = async function handler(req, res) {
  res.setHeader("Cache-Control", "no-store");

  if (req.method !== "POST") {
    res.setHeader("Allow", "POST");
    return sendError(res, 405, "Method not allowed");
  }

  const apiKey = process.env.GEMINI_API_KEY;
  if (!apiKey) return sendError(res, 500, "Gemini proxy is not configured");

  const ip = String(req.headers["x-forwarded-for"] || "unknown").split(",")[0].trim();
  if (isRateLimited(ip)) return sendError(res, 429, "Too many requests, try again in a minute");

  let body = req.body;
  if (typeof body === "string") {
    if (Buffer.byteLength(body) > MAX_BODY_BYTES) return sendError(res, 413, "Request too large");
    try {
      body = JSON.parse(body);
    } catch {
      return sendError(res, 400, "Invalid JSON");
    }
  }

  const contents = sanitizeContents(body?.contents);
  if (!contents) return sendError(res, 400, "Request must contain text or image parts");

  try {
    const upstream = await fetch(GEMINI_URL, {
      method: "POST",
      headers: { "Content-Type": "application/json", "x-goog-api-key": apiKey },
      body: JSON.stringify({ contents }),
    });
    const data = await upstream.json().catch(() => ({}));
    return res.status(upstream.status).json(data);
  } catch (err) {
    console.error("Gemini proxy upstream failure:", err);
    return sendError(res, 502, "Could not reach the AI service");
  }
};
