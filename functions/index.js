// E-point ödəniş nəticəsini qəbul edən funksiya (result_url)
const { onRequest } = require("firebase-functions/v2/https");
const { defineSecret } = require("firebase-functions/params");
const { initializeApp } = require("firebase-admin/app");
const { getFirestore, FieldValue } = require("firebase-admin/firestore");
const crypto = require("crypto");

initializeApp();

// Açar kodda YAZILMIR, Firebase Secret-də saxlanılır
const PRIVATE_KEY = defineSecret("EPOINT_PRIVATE_KEY");

exports.epointResult = onRequest(
  { region: "europe-west1", secrets: [PRIVATE_KEY] },
  async (req, res) => {
    if (req.method !== "POST") return res.status(405).send("POST only");

    const { data, signature } = req.body || {};
    if (typeof data !== "string" || typeof signature !== "string") {
      return res.status(400).send("Bad request");
    }

    // İmza yoxlaması: base64(sha1(private_key + data + private_key))
    const key = PRIVATE_KEY.value().trim();
    const expected = crypto.createHash("sha1").update(key + data + key).digest("base64");
    const a = Buffer.from(signature);
    const b = Buffer.from(expected);
    if (a.length !== b.length || !crypto.timingSafeEqual(a, b)) {
      return res.status(403).send("Bad signature");
    }

    const p = JSON.parse(Buffer.from(data, "base64").toString("utf8"));
    const orderId = String(p.order_id || "");
    if (!orderId || orderId.includes("/")) return res.status(400).send("No order_id");

    const db = getFirestore();
    const ref = db.collection("orders").doc(orderId);

    await db.runTransaction(async (t) => {
      const snap = await t.get(ref);
      if (!snap.exists || snap.get("paymentStatus") === "paid") return;

      const paidEnough = Math.abs(Number(p.amount) - Number(snap.get("totalAmount"))) < 0.01;
      const status = p.status !== "success" ? "failed" : paidEnough ? "paid" : "amount_mismatch";

      t.update(ref, {
        paymentStatus: status,
        paymentTransaction: p.transaction || null,
        paymentUpdatedAt: FieldValue.serverTimestamp(),
      });
    });

    res.status(200).send("OK");
  }
);
